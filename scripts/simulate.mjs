// Creates 200 orders and 100 moving riders, then checks the dispatch guarantees.
// Usage: node scripts/simulate.mjs   (env: BASE, ORDERS, RIDERS, SECRET)
import { createHmac, randomUUID } from 'node:crypto'

const BASE = process.env.BASE || 'http://localhost:8080'
const SECRET = process.env.SECRET || 'whsec_aiopen_r2_test'
const ORDERS = +(process.env.ORDERS || 200), RIDERS = +(process.env.RIDERS || 100)
const CITY = { lat: 12.9716, lng: 77.5946 }
const sleep = ms => new Promise(r => setTimeout(r, ms))

async function api(path, token, body, headers = {}, method = body ? 'POST' : 'GET') {
  const res = await fetch(BASE + path, {
    method, body: typeof body === 'string' ? body : body && JSON.stringify(body),
    headers: { 'Content-Type': 'application/json', ...(token && { Authorization: `Bearer ${token}` }), ...headers }
  })
  const data = await res.json().catch(() => ({}))
  if (!res.ok) throw Object.assign(new Error(`${method} ${path}: ${res.status} ${data.error?.code}`), { status: res.status })
  return data
}

const actors = await api('/api/eval/actors', null, { riders: RIDERS, restaurants: 10, customers: 40, near: CITY, rider_capacity: 2 })
const assigned = new Map()   // orderId -> Set of riderIds whose accept succeeded
const load = new Map()       // riderId -> Set of undelivered orderIds
const violations = []
let delivered = 0, running = true

async function rider({ id, token, capacity }) {
  const at = { lat: CITY.lat + (Math.random() - 0.5) * 0.03, lng: CITY.lng + (Math.random() - 0.5) * 0.03 }
  const mine = new Set()
  load.set(id, mine)
  let lastPing = 0
  while (running) {
    try {
      if (Date.now() - lastPing >= 5000) {
        at.lat += (Math.random() - 0.5) * 0.001; at.lng += (Math.random() - 0.5) * 0.001
        await api(`/api/riders/${id}/location`, token, at)
        lastPing = Date.now()
      }
      const { offers } = await api(`/api/riders/${id}/offers`, token)
      for (const f of offers) {
        if (Math.random() < 0.05) continue   // ignore some, so that timeouts happen
        const accept = () => api(`/api/riders/${id}/offers/${f.offer_id}/accept`, token, {})
        const results = await Promise.allSettled([accept(), accept()])   // deliberate double tap
        if (!results.some(r => r.status === 'fulfilled')) continue
        if (!assigned.has(f.order_id)) assigned.set(f.order_id, new Set())
        assigned.get(f.order_id).add(id)
        mine.add(f.order_id)
        if (mine.size > capacity) violations.push(`rider ${id} holds ${mine.size} orders`)
        deliver(token, f.order_id, mine)
      }
    } catch (e) { console.error(e.message) }
    await sleep(1000 + Math.random() * 500)
  }
}

async function deliver(token, orderId, mine) {
  try {
    await sleep(3000)
    await api(`/api/orders/${orderId}/status`, token, { status: 'PICKED_UP' })
    await sleep(5000)
    mine.delete(orderId)   // before the call: the server frees the slot during it
    await api(`/api/orders/${orderId}/status`, token, { status: 'DELIVERED' })
    delivered++
  } catch (e) { console.error(e.message) }
}

async function placeOrder(i) {
  const customer = actors.customers[i % actors.customers.length]
  const restaurant = actors.restaurants[i % actors.restaurants.length]
  const body = { restaurantId: restaurant.id, items: [{ name: 'Biryani', qty: 1, price: 180 }] }
  const headers = { 'Idempotency-Key': randomUUID() }
  const [order, again] = await Promise.all([api('/api/orders', customer.token, body, headers), api('/api/orders', customer.token, body, headers)])
  if (order.id !== again.id) violations.push('idempotency key created two orders')
  const raw = JSON.stringify({ id: `evt_${randomUUID()}`, type: 'payment.succeeded', data: { order_id: order.id, amount: order.total } })
  const t = Math.floor(Date.now() / 1000)
  const sig = `t=${t},v1=${createHmac('sha256', SECRET).update(`${t}.${raw}`).digest('hex')}`
  await api('/api/payments/webhook', null, raw, { 'X-Signature': sig })
  for (const status of ['ACCEPTED', 'READY']) await api(`/api/orders/${order.id}/status`, restaurant.token, { status })
}

actors.riders.forEach(rider)
await sleep(3000)
const started = Date.now(), jobs = []
for (let i = 0; i < ORDERS; i++) {
  jobs.push(placeOrder(i).catch(e => console.error(e.message)))
  await sleep(90000 / ORDERS)
}
await Promise.all(jobs)
while (delivered < ORDERS && Date.now() - started < 300000) {
  console.log(`assigned ${assigned.size}/${ORDERS}, delivered ${delivered}`)
  await sleep(5000)
}
running = false
for (const [orderId, riders] of assigned) if (riders.size > 1) violations.push(`order ${orderId} assigned to ${riders.size} riders`)
console.log(`\nassigned ${assigned.size}, delivered ${delivered}, violations ${violations.length}`)
violations.slice(0, 20).forEach(v => console.log(v))
process.exit(violations.length || delivered < ORDERS ? 1 : 0)
