# Local development

Use JDK 21, Node 22.12+ or 24, npm 10+, Docker Desktop and Chrome. Follow [Windows setup](README.md#windows-powershell-setup) with a private local environment file. Keep existing files intact. Check the database URL and port before starting Spring. A developer database with real business data is unsuitable for checkout tests.

## Phase 18 website

With the services below running, visit [home](http://localhost:4200/) in a signed-out session and [pricing](http://localhost:4200/pricing). Keep SMTP pointed at Mailpit. An empty MARKETING_SALES_WORKSPACE safely queues forms. To enable routing in a disposable database, use the [sales workspace steps](docs/PHASE_18_CUSTOMER_ACQUISITION.md). The [browser test](docs/PHASE_18_TESTING_GUIDE.md) creates its own temporary services and synthetic credentials. Export PUBLIC_WEBSITE_URL in the frontend build process for [production metadata](docs/PHASE_18_SEO_DEPLOYMENT.md). The Angular development server does not run the post-build generator.

## Docker Compose

Compose runs PostgreSQL 17.7 on port 55432 by default, SMTP on 1025 and the [Mailpit inbox](http://localhost:8025). Spring and Angular run on the host. No payment variables belong in the database or mail containers. Use a separate Compose project and database for payment tests. Stop a conflicting local stack or allocate different ports. The following assumes the three published ports are available.

```powershell
docker compose -p leadsrelay-paytest --env-file .env.example up -d postgres mailpit
docker compose -p leadsrelay-paytest --env-file .env.example ps
```

From a fresh terminal, check that DATABASE_URL, POSTGRES_USER, POSTGRES_PASSWORD, POSTGRES_PORT and POSTGRES_DB select only this project. Import matching defaults from .env.example using the README loop. Supply your own private overrides after the import. Keep APP_BILLING_SANDBOX, APP_BILLING_DEMO, PAYMENTS_ENABLED, PAYMENT_COLLECTIONS_ENABLED and OUTBOUND_DISPATCH_ENABLED false for the baseline. Configure registration URLs, versions and Mailpit as in the [billing test guide](docs/BILLING_TESTING_GUIDE.md). Start Spring in backend with `.\mvnw.cmd spring-boot:run`. Check [health](http://localhost:8080/actuator/health) and [Flyway V29](http://localhost:8080/actuator/flyway). In frontend run `npm ci` if needed, then `npm start`. The [SPA](http://localhost:4200) proxies /api to localhost:8080.

Run [mock tests](docs/PHASE_17_TESTING.md) without a merchant account. For the external TEST environment use [Paystack setup](docs/PHASE_17_PAYSTACK_SETUP.md) with a separate test identity and register a scoped HTTPS webhook. Manual billing still works with the gateway disabled. The Phase 16 simulator runs separately in local development. Never enable it alongside a merchant gateway.

Stop only this project with `docker compose -p leadsrelay-paytest --env-file .env.example stop`. Preserve its database and encryption keys together until testing and reconciliation are complete.
