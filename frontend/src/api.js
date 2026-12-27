export const API = import.meta.env.VITE_API_URL ?? 'http://localhost:8080'

export async function call(session, path, { method = 'GET', body, headers = {} } = {}) {
  const res = await fetch(API + path, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(session?.token && { Authorization: `Bearer ${session.token}` }),
      ...headers
    },
    body: body && JSON.stringify(body)
  })
  const data = await res.json().catch(() => ({}))
  if (!res.ok) throw new Error(data.error ? `${data.error.message} ${data.error.details?.join(', ') || ''}` : `Request failed (${res.status})`)
  return data
}
