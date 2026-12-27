# Deploy for free

## Option A (recommended): one Oracle Cloud Always Free server
Runs everything: app, Swagger, MongoDB, Redis, Kafka, HTTPS. It does not sleep.
Needs a credit or debit card for identity checks (virtual and prepaid cards are refused).

1. **GitHub.** Create a new public repository, then in the project folder:

       git init && git add . && git commit -m "Tomato Live"
       git branch -M main
       git remote add origin https://github.com/YOU/tomato-live.git
       git push -u origin main

   Check that `.env` is not listed on GitHub.
2. **Account.** Sign up at oracle.com/cloud/free. Pick a home region near you (it cannot be changed).
3. **Server.** Compute, Instances, Create. Image: Ubuntu 24.04. Shape: Ampere VM.Standard.A1.Flex,
   2 OCPU, 12 GB. Download the SSH private key. Note the public IP.
   If it says "out of capacity", try another availability domain or try again later.
4. **Open ports.** Instance, its subnet, Security List, add ingress rules from 0.0.0.0/0 for TCP 80 and 443.
5. **Connect** from your computer:

       ssh -i path/to/key ubuntu@YOUR_IP

6. **Install and start** (on the server):

       sudo iptables -I INPUT -p tcp -m multiport --dports 80,443 -j ACCEPT
       sudo netfilter-persistent save
       curl -fsSL https://get.docker.com | sudo sh
       git clone https://github.com/YOU/tomato-live.git && cd tomato-live
       cp .env.example .env
       openssl rand -hex 32          # copy this into JWT_SECRET
       nano .env                     # SITE_ADDRESS=your-ip-with-dashes.sslip.io, JWT_SECRET, ADMIN_PASSWORD, GEMINI_API_KEY
       sudo docker compose -f docker-compose.prod.yml up -d --build

7. **Check.** Wait a few minutes, then open `https://SITE_ADDRESS` and
   `https://SITE_ADDRESS/swagger-ui/index.html` in a private window.
8. **Verify** from your computer:

       BASE=https://SITE_ADDRESS ADMIN_PASSWORD=... node scripts/verify.mjs

Update later: `git pull && sudo docker compose -f docker-compose.prod.yml up -d --build`.
Logs: `sudo docker compose -f docker-compose.prod.yml logs -f backend`.
Oracle may reclaim Always Free servers that stay idle for a week, so check the link before it is graded.

## Option B (no card): Render + MongoDB Atlas + Aiven
Weaker: the backend sleeps after 15 idle minutes (about 1 minute to wake, and dispatch stops while asleep),
has 512 MB, and may not pass the load test. **Aiven's free Kafka is retired on 16 January 2027**, and its
data is deleted, so use this only if grading ends before then.

1. **Atlas:** create a free M0 cluster, a database user, allow access from 0.0.0.0/0, copy the
   connection string and add `/tomato` before the `?`.
2. **Aiven:** create a free Kafka service and a free Valkey (Redis-compatible) service. For Kafka,
   download the CA certificate, access certificate and access key. Create the topic `order.dispatch`
   with 2 partitions.
3. **Render, New, Web Service** from your repo: root directory `backend`, runtime Docker, plan Free.
   Environment variables:

   | Name | Value |
   |---|---|
   | MONGODB_URI | Atlas string |
   | REDIS_URL | Valkey service URI (starts rediss://) |
   | KAFKA_BOOTSTRAP | host:port from Aiven |
   | KAFKA_PARTITIONS / KAFKA_REPLICAS / KAFKA_CONCURRENCY | 2 / 2 / 2 |
   | SPRING_KAFKA_SECURITY_PROTOCOL | SSL |
   | SPRING_KAFKA_SSL_TRUST_STORE_TYPE, SPRING_KAFKA_SSL_KEY_STORE_TYPE | PEM, PEM |
   | SPRING_KAFKA_SSL_TRUST_STORE_CERTIFICATES | contents of ca.pem |
   | SPRING_KAFKA_SSL_KEY_STORE_CERTIFICATE_CHAIN | contents of service.cert |
   | SPRING_KAFKA_SSL_KEY_STORE_KEY | contents of service.key |
   | JWT_SECRET, ADMIN_PASSWORD | your own |
   | EVAL_ENABLED, MOCK_PAYMENTS, SEED_DEMO | true |
   | GEMINI_API_KEY | your key |
   | CORS_ORIGINS | your static site URL |

4. **Render, New, Static Site** from the same repo: root `frontend`, build `npm ci && npm run build`,
   publish `dist`, variable `VITE_API_URL` = your web service URL (no trailing slash).
5. Swagger is at `WEB-SERVICE-URL/swagger-ui/index.html`.
