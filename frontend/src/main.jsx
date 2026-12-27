import React, { useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { call } from './api'
import { AddressPicker } from './maps'
import Customer from './Customer'
import { Restaurant, Rider, Admin } from './Staff'
import 'leaflet/dist/leaflet.css'
import './styles.css'

const DEMO = [
  { role: 'CUSTOMER', name: 'Demo Customer', email: 'customer@demo.tomato', lat: 12.9716, lng: 77.5946, address: 'MG Road, Bengaluru' },
  { role: 'RESTAURANT', name: 'Demo Kitchen', email: 'kitchen@demo.tomato', lat: 12.9784, lng: 77.6408, address: 'Indiranagar, Bengaluru' },
  { role: 'RIDER', name: 'Demo Rider', email: 'rider@demo.tomato', lat: 12.9765, lng: 77.6300, address: 'Domlur, Bengaluru' }
]
const stored = () => { try { return JSON.parse(sessionStorage.getItem('sessions')) || [] } catch { return [] } }
const PANELS = { CUSTOMER: Customer, RESTAURANT: Restaurant, RIDER: Rider, ADMIN: Admin }

function App() {
  const [sessions, setSessions] = useState(stored)
  useEffect(() => sessionStorage.setItem('sessions', JSON.stringify(sessions)), [sessions])
  const [place, setPlace] = useState(null)
  const [active, setActive] = useState(0)
  const [error, setError] = useState('')
  const [form, setForm] = useState({ email: '', password: '', name: '', role: 'CUSTOMER', signup: false })
  const set = k => e => setForm({ ...form, [k]: e.target.value })

  async function demo() {
    try {
      const all = []
      for (const account of DEMO) {
        const body = { ...account, password: 'demo12345' }
        all.push(await call(null, '/api/auth/register', { method: 'POST', body })
          .catch(() => call(null, '/api/auth/login', { method: 'POST', body })))
      }
      setSessions(all); setActive(0); setError('')
    } catch (e) { setError(e.message) }
  }

  async function sign(e) {
    e.preventDefault()
    try {
      const { email, password, name, role, signup } = form
      if (signup && !place) return setError('Set your address on the map first.')
      const s = await call(null, `/api/auth/${signup ? 'register' : 'login'}`,
        { method: 'POST', body: signup ? { email, password, name, role, ...place } : { email, password } })
      setSessions([s]); setActive(0); setError('')
    } catch (err) { setError(err.message) }
  }

  return <>
    <header>
      <h1>Tomato Live</h1>
      <nav>
        {sessions.map((s, i) => <button key={s.id} aria-pressed={i === active} onClick={() => setActive(i)}>{s.role.toLowerCase()}</button>)}
        {sessions.length > 0 && <button onClick={() => setSessions([])}>Sign out</button>}
      </nav>
    </header>
    <main>
      {error && <p className="error" role="alert">{error}</p>}
      {sessions.length === 0 ? <section className="welcome">
        <h2>Follow dinner from the stove to your door.</h2>
        <button className="primary" onClick={demo}>Start a demo with all three roles</button>
        <form onSubmit={sign}>
          <input type="email" required placeholder="Email" value={form.email} onChange={set('email')} />
          <input type="password" required minLength={8} placeholder="Password" value={form.password} onChange={set('password')} />
          {form.signup && <>
            <input required placeholder="Name" value={form.name} onChange={set('name')} />
            <select value={form.role} onChange={set('role')}>{['CUSTOMER', 'RESTAURANT', 'RIDER'].map(r => <option key={r}>{r}</option>)}</select>
            <p>{form.role === 'CUSTOMER' ? 'Where should food be delivered?' : form.role === 'RESTAURANT' ? 'Where is your restaurant?' : 'Where are you now?'}</p>
            <AddressPicker value={place} onChange={setPlace} />
          </>}
          <button className="primary">{form.signup ? 'Create account' : 'Sign in'}</button>
          <button type="button" className="link" onClick={() => setForm({ ...form, signup: !form.signup })}>
            {form.signup ? 'I already have an account' : 'Create a new account'}</button>
        </form>
      </section>
        // every panel stays mounted so the rider keeps sending locations while you watch as the customer
        : sessions.map((s, i) => {
          const Panel = PANELS[s.role]
          return <div key={s.id} hidden={i !== active}><Panel session={s} /></div>
        })}
    </main>
  </>
}
createRoot(document.getElementById('root')).render(<App />)
