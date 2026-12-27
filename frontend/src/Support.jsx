import React, { useState } from 'react'
import { call } from './api'

const QUICK = ['Where is my order?', 'Why is it late?', 'What did I order?']

export default function Support({ session, orderId }) {
  const [chat, setChat] = useState([])
  const [text, setText] = useState('')
  const [busy, setBusy] = useState(false)

  async function ask(question) {
    if (!question.trim() || busy) return
    const history = chat.filter(m => !m.failed).slice(-6).map(({ role, text }) => ({ role, text: text.slice(0, 1000) }))
    setChat(c => [...c, { role: 'user', text: question }]); setText(''); setBusy(true)
    try {
      const r = await call(session, '/api/support/ask', { method: 'POST', body: { question, orderId, history } })
      setChat(c => [...c, { role: 'assistant', text: r.answer, source: r.source }])
    } catch (e) { setChat(c => [...c, { role: 'assistant', text: e.message, failed: true }]) }
    setBusy(false)
  }

  return <div>
    <h2>Ask support</h2>
    <div className="chat" aria-live="polite">
      {chat.map((m, i) => <p key={i} className={m.role}>{m.text}
        {m.source && <small>{m.source === 'model' ? 'AI answer' : 'Automatic answer'}</small>}</p>)}
      {busy && <p className="assistant">Checking your order…</p>}
    </div>
    <div className="actions">{QUICK.map(q => <button key={q} disabled={busy} onClick={() => ask(q)}>{q}</button>)}</div>
    <form className="bar" onSubmit={e => { e.preventDefault(); ask(text) }}>
      <input value={text} maxLength={500} placeholder="Type a question" onChange={e => setText(e.target.value)} />
      <button disabled={busy}>Send</button>
    </form>
  </div>
}
