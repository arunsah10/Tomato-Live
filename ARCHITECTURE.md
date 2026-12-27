# Architecture

One Spring Boot deployable with modules: auth, order, dispatch, location, tracking, payment, support, eval.

```mermaid
flowchart LR
  UI[React app] -->|REST| API[Order API]
  UI -.SSE.-> GW[Tracking gateway]
  Pay[Mock payment provider] -->|signed webhook| API
  API --> M[(MongoDB)]
  API -->|order ready| K[[Kafka order.dispatch]]
  K --> W[Dispatch worker]
  W --> M
  W -->|GEOSEARCH| R[(Redis)]
  Rider[Rider pings] --> L[Location ingestion] --> R
  L -->|publish| R
  R -->|pub/sub| GW
  API --> AI[Support: Gemini + tools]
  AI --> M
```

## Data model
| Store | Name | Holds |
|---|---|---|
| Mongo | users | role, email, password hash, lat, lng, address, menu; riders: capacity, slots (order ids) |
| Mongo | orders | customer, restaurant, rider, items, total, status, payment status, addresses, timeline, idempotency key |
| Mongo | offers | order, rider, status, expiresAt. Unique index on orderId where PENDING |
| Mongo | payment_events | processed webhook ids |
| Redis | riders:geo, riders:seen | latest position, last ping time |
| Redis | rider:{id}:orders, trk:{orderId} | active orders, ETA inputs |
| Redis | track:{orderId}, rl:* | pub/sub events, rate-limit counters |

## Concurrency
1. A slot is reserved only while `slots.size < capacity` (one conditional update).
2. A unique partial index allows one pending offer per order.
3. Accept needs `expiresAt > now`, expiry needs `expiresAt <= now`, so exactly one wins.
4. `riderId` is written only while null and the order still points to that offer.

No in-memory locks, so this holds with several instances.

**Late accept:** 409 OFFER_EXPIRED; the sweeper frees the slot and offers the next rider.

**Location writes:** a ping touches only Redis, never MongoDB. 1,000 riders is 200 pings per second.
To grow: pipeline the commands, add instances, shard the GEO key by city zone.

## Trade-offs
| Choice | Gain | Cost |
|---|---|---|
| Conditional writes, no transactions | works on one MongoDB node | a reconciler must repair partial work after a crash |
| Kafka carries order ids only; DB is the truth | duplicates and lost messages are harmless | a 3 s sweep reads MongoDB |
| Kafka rather than a Redis queue | partitions, consumer groups | the largest memory user |
| SSE rather than WebSocket | simple, reconnects itself | one direction; token in the query string for EventSource |
| Latest position only | cheap writes | no route history |
| Model answers checked by a status guard | no invented status | some good answers are replaced by the plain one |
| Single server deployment | free, always on | single point of failure |
