import React, { useCallback, useEffect, useRef, useState } from 'react'
import Support from './Support'
import { API, call } from './api'
import { AddressPicker, RouteMap } from './maps'
import useOrders from './useOrders'

const newKey = () => crypto.randomUUID?.() || `${Date.now()}-${Math.random()}`
const listItems = o => o.items.map(i => `${i.qty} × ${i.name}`).join(', ')
const STEPS = ['PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED']

function Tracker({ session, order }) {
  const [live, setLive] = useState({})
  useEffect(() => {
    const stream = new EventSource(`${API}/api/orders/${order.id}/track?token=${session.token}`)
    const on = e => setLive(prev => ({ ...prev, ...JSON.parse(e.data) }))
    ;['snapshot', 'status', 'location'].forEach(n => stream.addEventListener(n, on))
    return () => stream.close()
  }, [order.id])

  const status = order.status === 'CANCELLED' ? 'CANCELLED' : live.status || order.status
  if (status === 'CANCELLED') return <p className="notice" role="status">{order.cancelMessage || 'This order was cancelled.'}</p>
  return <>
    <ol className="steps">{STEPS.map((s, i) => <li key={s} className={i <= STEPS.indexOf(status) ? 'done' : ''}>{s.replace('_', ' ').toLowerCase()}</li>)}</ol>
    <p className="eta">{status === 'DELIVERED' ? 'Delivered'
      : live.etaSeconds != null ? `${Math.max(1, Math.round(live.etaSeconds / 60))} min away` : 'Estimating arrival'}</p>
    <RouteMap order={order} rider={status === 'DELIVERED' ? null : live.location} />
  </>
}

export default function Customer({ session }) {
  const { orders, error, run } = useOrders(session)
  const [me, setMe] = useState(null)
  const [draft, setDraft] = useState(null)
  const [restaurants, setRestaurants] = useState(null)
  const [search, setSearch] = useState('')
  const [selected, setSelected] = useState(null)
  const [chosen, setChosen] = useState('')
  const [cart, setCart] = useState({})
  const [busy, setBusy] = useState(false)
  const key = useRef(newKey())   // same cart, same key: a double click cannot create two orders
  const order = orders.find(o => o.id === selected) || orders[0]

  useEffect(() => { run(async () => setMe(await call(session, '/api/me'))) }, [])
  const find = useCallback(() => call(session, `/api/restaurants?q=${encodeURIComponent(search)}`).then(setRestaurants).catch(() => {}), [session, search])
  const restaurant = restaurants?.find(r => r.id === chosen)
  const total = restaurant?.menu.reduce((sum, m) => sum + m.price * (cart[m.name] || 0), 0) || 0
  const choose = id => { setChosen(id); setCart({}); key.current = newKey() }
  const add = (name, by) => { setCart(c => ({ ...c, [name]: Math.max(0, Math.min(20, (c[name] || 0) + by)) })); key.current = newKey() }
  useEffect(() => { find(); const t = setInterval(find, 10000); return () => clearInterval(t) }, [find, me?.lat, me?.lng])

  const save = () => run(async () => {
    setMe(await call(session, '/api/me/address', { method: 'PUT', body: { lat: draft.lat, lng: draft.lng, address: draft.address } }))
    setDraft(null); setRestaurants(null); choose('')
  })
  const place = () => run(async () => {
    setBusy(true)
    try {
      const items = Object.entries(cart).filter(([, qty]) => qty > 0).map(([name, qty]) => ({ name, qty }))
      const o = await call(session, '/api/orders', { method: 'POST', headers: { 'Idempotency-Key': key.current },
        body: { restaurantId: chosen, items } })
      setSelected(o.id); setCart({}); key.current = newKey()
    } finally { setBusy(false) }
  })

  return <>
    <section className="address">
      <span>Delivering to: <b>{me?.address || 'your saved location'}</b></span>
      <button onClick={() => setDraft(draft ? null : me)} disabled={!me}>{draft ? 'Close' : 'Change address'}</button>
    </section>
    {draft && <><AddressPicker value={draft} onChange={setDraft} /><button className="primary" onClick={save}>Save address</button></>}
    {error && <p className="error" role="alert">{error}</p>}
    <div className="columns">
      <section>
        <h2>Restaurants near you</h2>
        <input placeholder="Search restaurants by name" value={search} onChange={e => setSearch(e.target.value)} />
        {restaurants?.length === 0 && (search
          ? <p>No restaurant named “{search}” within 20 km.</p>
          : <p className="notice">You are out of our delivery area. We only search restaurants up to 20 km from your address.</p>)}
        {restaurants?.length > 0 && <select aria-label="Restaurant" value={chosen} onChange={e => choose(e.target.value)}>
          <option value="">Choose a restaurant ({restaurants.length} nearby)</option>
          {restaurants.map(r => <option key={r.id} value={r.id}>{r.name}, {r.distanceKm} km</option>)}
        </select>}
        {restaurant && <article>
          <p>{restaurant.address}</p>
          {restaurant.menu.map(m => <div className="row" key={m.name}>
            <span>{m.name}, ₹{m.price}</span>
            <span className="actions">
              <button aria-label={`Remove ${m.name}`} disabled={!cart[m.name]} onClick={() => add(m.name, -1)}>−</button>
              <b>{cart[m.name] || 0}</b>
              <button aria-label={`Add ${m.name}`} onClick={() => add(m.name, 1)}>+</button>
            </span>
          </div>)}
          <button className="primary" disabled={!total || busy} onClick={place}>Place order, ₹{total}</button>
        </article>}
        <h2>Your orders</h2>
        {orders.length === 0 && <p>No orders yet.</p>}
        {orders.map(o => <div className="row" key={o.id}>
          <button className="link" onClick={() => setSelected(o.id)}>{listItems(o)} from {o.restaurantName}, {o.status.toLowerCase().replace('_', ' ')}</button>
          {o.status === 'PLACED' && <button onClick={() => run(() => call(session, `/api/orders/${o.id}/status`, { method: 'POST', body: { status: 'CANCELLED' } }))}>Cancel</button>}
          {o.status === 'PLACED' && o.paymentStatus === 'PENDING' &&
            <button className="primary" onClick={() => run(() => call(session, `/api/payments/mock/${o.id}`, { method: 'POST' }))}>Pay ₹{o.total}</button>}
        </div>)}
      </section>
      <section>
        {order && <><h2>Tracking</h2><Tracker key={order.id} session={session} order={order} />
          <Support key={order.id} session={session} orderId={order.id} /></>}
      </section>
    </div>
  </>
}
