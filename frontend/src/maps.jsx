import React, { useEffect, useRef, useState } from 'react'
import L from 'leaflet'

const tiles = map => L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { attribution: '© OpenStreetMap' }).addTo(map)
const geocode = path => fetch(`https://nominatim.openstreetmap.org/${path}&format=jsonv2`).then(r => r.json())
// tooltips are HTML, and names are typed by users
const esc = s => String(s ?? '').replace(/[&<>"']/g, c => `&#${c.charCodeAt(0)};`)
const badge = icons => L.divIcon({ className: '', iconSize: [10 + icons.length * 26, 36], iconAnchor: [5 + icons.length * 13, 18],
  html: `<div class="badge ${icons.length > 1 ? 'stack' : ''}">${icons.join('')}</div>` })

/** Markers closer than a badge width are merged into one that shows, and names, all of them. */
function draw(map, layer, points) {
  layer.clearLayers()
  const groups = []
  for (const p of points) {
    const px = map.latLngToLayerPoint([p.lat, p.lng])
    const near = groups.find(g => g.px.distanceTo(px) < 38)
    near ? near.items.push(p) : groups.push({ px, items: [p] })
  }
  for (const { items } of groups)
    L.marker([items[0].lat, items[0].lng], { icon: badge(items.map(i => i.icon)) })
      .bindTooltip(items.map(i => `${i.icon} ${esc(i.label)}`).join('<br>'), { direction: 'top', offset: [0, -18] })
      .addTo(layer)
}

/** Choose an address by search, map click or GPS. */
export function AddressPicker({ value, onChange }) {
  const el = useRef(), map = useRef(), pin = useRef(), change = useRef(onChange)
  const [search, setSearch] = useState('')
  const [note, setNote] = useState('')
  change.current = onChange

  async function pick(lat, lng) {
    change.current({ lat, lng, address: `${lat.toFixed(5)}, ${lng.toFixed(5)}` })
    try {
      const r = await geocode(`reverse?lat=${lat}&lon=${lng}`)
      if (r.display_name) change.current({ lat, lng, address: r.display_name.slice(0, 300) })
    } catch { /* coordinates are still usable */ }
  }

  useEffect(() => {
    map.current = L.map(el.current).setView([value?.lat ?? 12.9716, value?.lng ?? 77.5946], 13)
    tiles(map.current)
    map.current.on('click', e => pick(e.latlng.lat, e.latlng.wrap().lng))
    const sized = new ResizeObserver(() => map.current.invalidateSize())
    sized.observe(el.current)
    return () => { sized.disconnect(); map.current.remove(); pin.current = null }
  }, [])

  useEffect(() => {
    if (!value) return
    if (pin.current) pin.current.setLatLng([value.lat, value.lng])
    else pin.current = L.marker([value.lat, value.lng], { icon: badge(['📍']) }).addTo(map.current)
    map.current.panTo([value.lat, value.lng])
  }, [value?.lat, value?.lng])

  async function find() {
    setNote('')
    try {
      const [hit] = await geocode(`search?limit=1&q=${encodeURIComponent(search)}`)
      if (!hit) return setNote('No place found. Click the map instead.')
      change.current({ lat: +hit.lat, lng: +hit.lon, address: hit.display_name.slice(0, 300) })
      map.current.setZoom(15)
    } catch { setNote('Search is unavailable. Click the map instead.') }
  }

  return <div className="picker">
    <div className="bar">
      <input placeholder="Search area or street" value={search} onChange={e => setSearch(e.target.value)}
        onKeyDown={e => { if (e.key === 'Enter') { e.preventDefault(); find() } }} />
      <button type="button" onClick={find}>Search</button>
      <button type="button" onClick={() => navigator.geolocation?.getCurrentPosition(
        p => pick(p.coords.latitude, p.coords.longitude), () => setNote('Location permission was not given.'))}>Use my location</button>
    </div>
    <div ref={el} className="map" />
    <p>{note || value?.address || 'Click the map to set your address.'}</p>
  </div>
}

/** Restaurant, home and rider on one map. */
export function RouteMap({ order, rider }) {
  const el = useRef(), map = useRef(), layer = useRef(), latest = useRef()
  latest.current = [
    { ...order.pickup, icon: '🍽️', label: `Restaurant: ${order.restaurantName || ''}` },
    { ...order.dropoff, icon: '🏠', label: 'Delivery address' },
    ...(rider ? [{ ...rider, icon: '🛵', label: 'Rider' }] : [])
  ]
  const redraw = () => draw(map.current, layer.current, latest.current)

  useEffect(() => {
    const a = order.pickup, b = order.dropoff
    map.current = L.map(el.current).setView([a.lat, a.lng], 13)
    tiles(map.current)
    L.polyline([[a.lat, a.lng], [b.lat, b.lng]], { color: '#1f4d36', dashArray: '6 8' }).addTo(map.current)
    layer.current = L.layerGroup().addTo(map.current)
    const fit = () => map.current.fitBounds([[a.lat, a.lng], [b.lat, b.lng]], { padding: [40, 40], maxZoom: 15, animate: false })
    fit()
    map.current.on('zoomend', redraw)
    // a map created in a hidden tab has no size yet, so fit again once it does
    const sized = new ResizeObserver(() => { if (el.current?.clientWidth) { map.current.invalidateSize(); fit(); redraw() } })
    sized.observe(el.current)
    return () => { sized.disconnect(); map.current.remove() }
  }, [order.id])

  useEffect(redraw, [order.id, rider?.lat, rider?.lng])

  return <>
    <div ref={el} className="map" />
    <p className="addresses">
      🍽️ <b>Restaurant:</b> {order.restaurantName} {order.restaurantAddress}<br />
      🏠 <b>Home:</b> {order.dropAddress || `${order.dropoff.lat}, ${order.dropoff.lng}`}<br />
      🛵 Rider. {order.distanceKm} km from restaurant to home.
    </p>
  </>
}
