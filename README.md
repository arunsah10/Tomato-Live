# Tomato Live

Order dispatch and live tracking. Java 21, Spring Boot, MongoDB, Redis, Kafka, React.

- Live app: _add your link_
- Swagger: _your link_/swagger-ui/index.html (also /docs)
- Design: [ARCHITECTURE.md](ARCHITECTURE.md). Hosting: [DEPLOY.md](DEPLOY.md)

## Run locally
Needs Docker only:

    cp .env.example .env          # optional: add GEMINI_API_KEY
    docker compose --profile full up --build

App http://localhost:3000, API http://localhost:8080, Swagger http://localhost:8080/swagger-ui/index.html

For development (JDK 21, Maven 3.9+, Node 20+):

    docker compose up -d
    cd backend && EVAL_ENABLED=true MOCK_PAYMENTS=true SEED_DEMO=true mvn spring-boot:run
    cd frontend && npm install && npm run dev      # second terminal, http://localhost:5173

## Test logins (when SEED_DEMO=true)
| Role | Email | Password |
|---|---|---|
| Customer | customer@demo.tomato | demo12345 |
| Restaurant | kitchen@demo.tomato | demo12345 |
| Rider | rider@demo.tomato | demo12345 |
| Admin | admin@tomato.local | the ADMIN_PASSWORD you set (local default admin12345) |

"Start a demo" signs in the first three in one tab.

## How the flow works
1. Customer sets an address, picks a restaurant within 20 km, adds dishes and places **one order**.
2. Customer pays. The mock provider signs a webhook, which is verified like any other.
3. Restaurant accepts, then marks the food ready. It can cancel until pickup.
4. A Kafka worker offers the order to the best rider within 5 km. The rider has 30 seconds.
5. Rider picks up, moves ¼, ½, ¾, home, and marks delivered. The customer watches over SSE.

## Verify every requirement
    BASE=http://localhost:8080 ADMIN_PASSWORD=admin12345 node scripts/verify.mjs   # PASS/FAIL per requirement
    BASE=http://localhost:8080 node scripts/simulate.mjs                           # 200 orders, 100 riders
    BASE=http://localhost:8080 ORDERS=300 node scripts/simulate.mjs                # the grading load
    cd backend && mvn test                                                         # needs Docker

## API
| Method and path | Who | Body |
|---|---|---|
| POST /api/auth/register, /login | anyone | email, password, name, role, lat, lng, address |
| GET /api/me, PUT /api/me/address | signed in | lat, lng, address |
| GET /api/restaurants?q= | customer | within 20 km |
| POST /api/orders (Idempotency-Key) | customer | {restaurantId, items:[{name, qty, price}], dropoff?:{lat,lng}} |
| GET /api/orders, /api/orders/{id} | involved parties | |
| POST /api/orders/{id}/status | by role | {status, reason?} |
| GET /api/orders/{id}/track | involved parties | SSE: snapshot, status, location. Bearer header or ?token= |
| POST /api/riders/{id}/location | that rider | {lat, lng} |
| GET /api/riders/{id}/offers, /route | that rider | |
| POST /api/riders/{id}/offers/{offerId}/accept | that rider | |
| POST /api/payments/webhook | signed | {id, type, data:{order_id, amount}} |
| POST /api/payments/mock/{orderId} | customer | only with MOCK_PAYMENTS=true |
| POST /api/support/ask | customer | {question, orderId?, history?} |
| GET /api/admin/delays | admin | |
| POST /api/eval/actors | test hook | only with EVAL_ENABLED=true |

`price` is used only for test restaurants without a menu. Errors are always
`{"error":{"code","message","details"}}`. A replayed webhook returns 200 `{"duplicate":true}` and changes nothing.

AI support tools: `get_order`, `get_delay_reason`, `list_my_orders`.

## Feature status
Update the last column after running verify.mjs against your live link.

| Item | Implemented | Verified live |
|---|---|---|
| M1 auth and roles | yes | |
| M2 state machine, idempotency | yes | |
| M3 Redis GEO, offline after 60 s | yes | |
| M4 dispatch, 30 s offers | yes | |
| M5 SSE tracking and ETA | yes | |
| M6 signed webhook | yes | |
| M7 AI support, delay reasons | yes | |
| G1 race tests, G2 simulator | yes | |
| Bonus: batching, surge-aware, rate limiting | yes | |

## Known limits
- An assigned rider who goes offline is flagged, not replaced.
- ETA uses straight-line distance ×1.3 at 20 km/h and 15 minutes of preparation. For the second drop of a
  double delivery it does not include the first stop.
- Payments are mocked. Address search uses the public OpenStreetMap geocoder (light use only).

## AI usage log
| What | How AI was used | My review |
|---|---|---|
| Backend, frontend, scripts, deployment files, docs | Generated with Claude from the brief and my change requests | _what you read, ran and changed_ |
| Features I asked for after testing | address map, 20 km search, cart, map icons, cancellation message, double delivery | _your notes_ |
| Customer support at runtime | Google Gemini with tool calls, checked by a status guard | |
