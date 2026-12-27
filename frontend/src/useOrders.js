import { useCallback, useEffect, useState } from 'react'
import { call } from './api'

export default function useOrders(session) {
  const [orders, setOrders] = useState([])
  const [error, setError] = useState('')
  const load = useCallback(() => call(session, '/api/orders').then(setOrders).catch(e => setError(e.message)), [session])
  useEffect(() => { load(); const t = setInterval(load, 3000); return () => clearInterval(t) }, [load])
  const run = async fn => { try { setError(''); await fn(); await load() } catch (e) { setError(e.message) } }
  return { orders, error, run }
}
