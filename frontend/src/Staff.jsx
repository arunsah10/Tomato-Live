import React, { useEffect, useRef, useState } from 'react'
import { call } from './api'
import { AddressPicker, RouteMap } from './maps'
import useOrders from './useOrders'

const move = (session, id, status, reason) => call(session, `/api/orders/${id}/status`, { method: 'POST', body: { status, reason } })
const short = id => id.slice(0, 8)

function kitchenState(o) {
  if (o.status === 'PLACED') return o.paymentStatus === 'PAID' ? 'New order, paid' : 'Waiting for payment'
  if (o.status === 'ACCEPTED') return 'Preparing'
  if (o.status === 'READY') return o.riderId ? 'Ready. Rider assigned and coming to pick up' : 'Ready. Looking for a rider within 5 km'
  if (o.status === 'PICKED_UP') return 'Food picked up by the rider'
  if (o.status === 'DELIVERED') return 'Delivered to the customer'
  return `Cancelled by ${o.cancelledBy?.toLowerCase()}`
}

export function Restaurant({ session }) {
  const { orders, error, run } = useOrders(session)
  const [me, setMe] = useState(null)
  const [draft, setDraft] = useState(null)
  useEffect(() => { run(async () => setMe(await call(session, '/api/me'))) }, [])
  const next = { PLACED: ['ACCEPTED', 'Accept order'], ACCEPTED: ['READY', 'Food is ready'] }

  return <section>
    <h2>{me?.name || 'Kitchen'}</h2>
    <div className="address"><span>{me?.address}</span><button disabled={!me} onClick={() => setDraft(draft ? null : me)}>{draft ? 'Close' : 'Change address'}</button></div>
    {draft && <><AddressPicker value={draft} onChange={setDraft} /><button className="primary" onClick={() => run(async () => {
      setMe(await call(session, '/api/me/address', { method: 'PUT', body: { lat: draft.lat, lng: draft.lng, address: draft.address } }))
      setDraft(null)
    })}>Save address</button></>}
    {error && <p className="error" role="alert">{error}</p>}
    {orders.length === 0 && <p>Waiting for the first order.</p>}
    {orders.map(o => <div className="row" key={o.id}>
      <span><b>{kitchenState(o)}</b><br />{short(o.id)}: {o.items.map(i => `${i.qty} × ${i.name}`).join(', ')}, ₹{o.total}</span>
      <span className="actions">
        {next[o.status] && <button className="primary" disabled={o.paymentStatus !== 'PAID'}
          onClick={() => run(() => move(session, o.id, next[o.status][0]))}>{next[o.status][1]}</button>}
        {['PLACED', 'ACCEPTED', 'READY'].includes(o.status) && <button onClick={() => {
          if (window.confirm('Cancel this order? The customer will be told.')) run(() => move(session, o.id, 'CANCELLED'))
        }}>Cancel order</button>}
      </span>
    </div>)}
  </section>
}

export function Rider({ session }) {
  const { orders, error, run } = useOrders(session)
  const [online, setOnline] = useState(true)
  const [offers, setOffers] = useState([])
  const [at, setAt] = useState(null)
  const [stops, setStops] = useState([])
  const [relocating, setRelocating] = useState(null)
  const position = useRef(null)
  const legStart = useRef(null)   // where the current trip to a home began
  const base = `/api/riders/${session.id}`
  const active = orders.filter(o => !['DELIVERED', 'CANCELLED'].includes(o.status))

  const send = async p => {
    position.current = p
    setAt(p)
    if (online) await call(session, `${base}/location`, { method: 'POST', body: p })
  }

  useEffect(() => { run(async () => { const me = await call(session, '/api/me'); position.current = { lat: me.lat, lng: me.lng }; setAt(position.current) }) }, [])

  useEffect(() => {
    if (!online) return
    // pings every 5 seconds, moving or not, so the server keeps the rider online
    const ping = () => position.current && call(session, `${base}/location`, { method: 'POST', body: position.current }).catch(() => {})
    const poll = () => {
      call(session, `${base}/offers`).then(r => setOffers(r.offers)).catch(() => {})
      call(session, `${base}/route`).then(setStops).catch(() => {})
    }
    ping(); poll()
    const a = setInterval(ping, 5000), b = setInterval(poll, 2000)
    return () => { clearInterval(a); clearInterval(b) }
  }, [online, at === null])

  const ride = (o, fraction) => run(() => {
    const from = legStart.current || o.pickup
    return send({ lat: from.lat + (o.dropoff.lat - from.lat) * fraction, lng: from.lng + (o.dropoff.lng - from.lng) * fraction })
  })
  const pickUp = o => run(async () => { await send(o.pickup); legStart.current = o.pickup; await move(session, o.id, 'PICKED_UP') })
  const deliver = o => run(async () => { await send(o.dropoff); await move(session, o.id, 'DELIVERED'); legStart.current = o.dropoff })
  const next = stops[0]

  return <section>
    <h2>Deliveries</h2>
    <label><input type="checkbox" checked={online} onChange={e => setOnline(e.target.checked)} /> Online and sharing location</label>
    <p>Offers come from restaurants within 5 km of you. {at && `You are at ${at.lat.toFixed(4)}, ${at.lng.toFixed(4)}.`}</p>
    {active.length === 0 && <button onClick={() => setRelocating(relocating ? null : at)}>{relocating ? 'Close map' : 'Move to another spot'}</button>}
    {relocating && <><AddressPicker value={relocating} onChange={setRelocating} />
      <button className="primary" onClick={() => run(async () => { await send({ lat: relocating.lat, lng: relocating.lng }); setRelocating(null) })}>I am here now</button></>}
    {error && <p className="error" role="alert">{error}</p>}
    {active.length > 1 && <p className="notice">Double delivery. Route: {stops.map(s => `${s.type.toLowerCase()} ${short(s.orderId)}`).join(', then ')}</p>}

    {offers.map(f => <div className="row offer" key={f.offer_id}>
      <span><b>New order {short(f.order_id)}</b><br />
        Pick up: {f.order?.restaurantName} {f.order?.restaurantAddress}<br />
        Deliver: {f.order?.dropAddress} ({f.order?.distanceKm} km)</span>
      <button className="primary" onClick={() => run(async () => {
        await call(session, `${base}/offers/${f.offer_id}/accept`, { method: 'POST' })
        setOffers(all => all.filter(x => x.offer_id !== f.offer_id))
      })}>Accept</button>
    </div>)}
    {offers.length === 0 && active.length === 0 && <p>No offers right now.</p>}

    {active.map(o => <article key={o.id}>
      <h3>Order {short(o.id)}{next?.orderId === o.id && ' (next stop)'}</h3>
      <RouteMap order={o} rider={at} />
      {o.status === 'READY' ? <div className="actions">
        <button onClick={() => run(() => send(o.pickup))}>Go to restaurant</button>
        <button className="primary" onClick={() => pickUp(o)}>Pick up food</button>
      </div> : <div className="actions">
        <button onClick={() => ride(o, 0.25)}>Covered 1/4</button>
        <button onClick={() => ride(o, 0.5)}>Covered 1/2</button>
        <button onClick={() => ride(o, 0.75)}>Covered 3/4</button>
        <button onClick={() => ride(o, 1)}>Reached home</button>
        <button className="primary" onClick={() => deliver(o)}>Mark delivered</button>
      </div>}
    </article>)}

    {orders.filter(o => !active.includes(o)).slice(0, 10).map(o => <div className="row" key={o.id}>
      <span>{short(o.id)}: {o.status === 'CANCELLED' ? `cancelled by ${o.cancelledBy?.toLowerCase()}, do not deliver` : 'delivered'}</span>
    </div>)}
  </section>
}

export function Admin({ session }) {
  const [report, setReport] = useState({ counts: {}, orders: [] })
  useEffect(() => {
    const load = () => call(session, '/api/admin/delays').then(setReport).catch(() => {})
    load()
    const t = setInterval(load, 5000)
    return () => clearInterval(t)
  }, [])
  return <section>
    <h2>Late orders</h2>
    {report.orders.length === 0 && <p>Nothing is running late.</p>}
    {Object.entries(report.counts).map(([k, v]) => <p key={k}><b>{v}</b> {k.replaceAll('_', ' ').toLowerCase()}</p>)}
    {report.orders.map(o => <div className="row" key={o.orderId}><span>{short(o.orderId)} {o.reason.toLowerCase()}</span><span>{o.minutesLate} min late</span></div>)}
  </section>
}
