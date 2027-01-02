# LeadsRelay

Phase 18 adds the [public website](docs/PHASE_18_MARKETING_WEBSITE.md), [published pricing](docs/PHASE_18_PUBLIC_PRICING.md) and [Customer Acquisition](docs/PHASE_18_CUSTOMER_ACQUISITION.md). Open `/` signed out or use **Platform administration → Customer Acquisition** with MFA. New enquiries wait safely until an internal sales workspace is approved and configured. See the [Phase 18 delivery report](docs/PHASE_18_DELIVERY_REPORT.md), [test guide](docs/PHASE_18_TESTING_GUIDE.md), [HTTP API](docs/PHASE_18_API.md), [hosting changes](docs/PHASE_18_SEO_DEPLOYMENT.md) and [go-live checklist](docs/PHASE_18_GO_LIVE_CHECKLIST.md).

Phase 17 extends the existing Billing screens with hosted card checkout, recurring collections and financial administration. Processing and collections default to disabled. Start with [local development](LOCAL_DEVELOPMENT.md), [Paystack setup](docs/PHASE_17_PAYSTACK_SETUP.md), [payment architecture](docs/PHASE_17_PAYMENT_GATEWAYS.md), [API](docs/phase-17-openapi.yaml), [verification evidence](docs/PHASE_17_PROGRESS.md) and the [go-live checklist](docs/PHASE_17_GO_LIVE_CHECKLIST.md).

LeadsRelay is an independent lead-management product for service providers. It includes workspace IAM, sales pipelines, assignment and handover, follow-up work, a shared inbox, WhatsApp inbound and outbound messaging, Facebook Messenger Page enquiries and replies, Instagram professional messaging, and Facebook Lead Ads Instant Forms with per-form mapping and submission review.

Phase 16 adds [subscription plans, billing and entitlements](docs/PHASE_16_SUBSCRIPTIONS_BILLING_ENTITLEMENTS.md). Verified businesses start a configurable trial. Existing businesses keep Legacy access. Open **Administration → Billing & Subscription** or **Platform administration → Subscriptions & billing**. See [local testing and demo accounts](docs/BILLING_TESTING_GUIDE.md), [rollout](docs/BILLING_ARCHITECTURE.md), [payment integration](docs/PAYMENT_PROVIDER_INTEGRATION.md) and [verification](docs/PHASE_16_PROGRESS.md). Manual payments are available by default. The simulated payment provider requires explicit local configuration.

Phase 15 adds [self-service registration](docs/BUSINESS_REGISTRATION_GUIDE.md), resumable onboarding, lifecycle enforcement and a separate [platform portal](docs/PLATFORM_ADMIN_GUIDE.md). Start with [email and document configuration](docs/EMAIL_CONFIGURATION.md). See [architecture and API changes](docs/PHASE_15_BUSINESS_ONBOARDING.md), [acceptance evidence](docs/PHASE_15_PROGRESS.md) and [the original commercial design](docs/FUTURE_SUBSCRIPTIONS_AND_BILLING.md).

Phase 14 adds the [dashboard and reports](docs/REPORTING_METRICS.md), [commission management](docs/COMMISSION_MANAGEMENT.md) and audited CSV downloads. Commissions start disabled. See [permissions](docs/REPORTING_PERMISSIONS.md), [testing](docs/PHASE_14_TESTING.md) and the [delivery log](docs/PHASE_14_PROGRESS.md).

Phase 13 adds [workspace configuration](docs/WORKSPACE_CONFIGURATION.md), configurable pipelines, custom lead fields, availability, escalation policies and [automatic routing](docs/AUTOMATIC_ROUTING.md). Routing starts off. Use **Workspace settings** to simulate rules before enabling them. The [Phase 13 report](docs/PHASE_13_PROGRESS.md) covers migration, verification and manual acceptance.

For Instagram Business and Creator accounts linked to a Facebook Page, start with the [Instagram setup guide](docs/INSTAGRAM_SETUP_GUIDE.md). See the [Phase 12 architecture and endpoints](docs/PHASE_12_INSTAGRAM_MESSAGING.md), [testing and pilot checklist](docs/PHASE_12_TESTING.md) and [progress report](docs/PHASE_12_PROGRESS.md). Instagram uses Facebook Login, its own signed callback and the existing shared inbox. An entered username alone cannot start a DM. Live verification requires authorised test accounts.

For Facebook Messenger, follow the [Page setup guide](docs/FACEBOOK_MESSENGER_SETUP.md), [testing guide](docs/FACEBOOK_MESSENGER_TESTING.md), [integration and API reference](docs/PHASE_11_FACEBOOK_MESSENGER.md) and [Phase 11 progress report](docs/PHASE_11_PROGRESS.md). Messenger and Lead Ads share the signed Facebook Page callback. They have separate connection grants, health and controls. The outbound dispatch switch applies to Messenger, WhatsApp and Instagram.

For starting WhatsApp conversations from a lead, contact or the Shared Inbox, see [Outbound conversations](docs/OUTBOUND_CONVERSATIONS.md) for setup, permissions, consent, API endpoints and verification steps.

The Angular 21 UI uses the free Mantis v5.3.0 layout and guarded, lazy-loaded routes. See the [migration plan](docs/MANTIS_IMPLEMENTATION_PLAN.md), [progress and verification](docs/MANTIS_IMPLEMENTATION_PROGRESS.md), [frontend architecture](docs/FRONTEND_ARCHITECTURE.md), [design system](docs/UI_DESIGN_SYSTEM.md) and [regression checklist](docs/UI_REGRESSION_CHECKLIST.md). For production hosting, forward `/api` to Spring and serve `index.html` for client routes such as `/leads` and `/inbox`. Keep static files and API errors out of the route fallback.

## Implementation defaults

Because the repository began with requirements only, Phase 1 uses a single repository with Java 21, Spring Boot 3.5.16, Maven 3.9.12 (wrapper), Angular 21, Node.js 22, PostgreSQL 17.7, Flyway, Docker Compose, and GitHub Actions. `backend/` and `frontend/` are independent application shells. Database migrations are the sole schema authority.

## Windows PowerShell setup

Prerequisites: Git, JDK 21 with `JAVA_HOME` set to the JDK installation directory (for example `C:\Program Files\Java\jdk-21`, not its `bin` directory), Node.js 22.12 or newer (Node 24 is also supported by Angular 21), npm 10+, Docker Desktop with Compose v2, and PowerShell 7. A global Maven installation is not required.

```powershell
git clone https://github.com/RudyardMadoro/LeadsRelay.git
Set-Location .\LeadsRelay
Copy-Item .env.example .env
docker compose --env-file .env up -d postgres mailpit
docker compose --env-file .env ps
```

Docker Compose reads `.env`. The backend reads the same named variables from the current process, so import the safe local file before starting it:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'
Get-Content -LiteralPath .env | ForEach-Object {
  $line = $_.Trim()
  if ($line -and -not $line.StartsWith('#')) {
    $name, $value = $line -split '=', 2
    Set-Item -Path "Env:$name" -Value $value
  }
}
Set-Location .\backend
.\mvnw.cmd spring-boot:run
```

In a second PowerShell window:

```powershell
Set-Location C:\codes\LeadsRelay\frontend
npm ci
npm start
```

Open `http://localhost:4200`. The API health check is:

```powershell
Invoke-RestMethod http://localhost:8080/actuator/health | ConvertTo-Json -Depth 5
```

It returns HTTP 200 with top-level `status` and the `db` component equal to `UP`. `Invoke-RestMethod http://localhost:8080/actuator/flyway` should list the migrations through `V29` with state `SUCCESS`. Check PostgreSQL independently with:

```powershell
docker compose exec postgres pg_isready -U leadsrelay -d leadsrelay
docker compose exec postgres psql -U leadsrelay -d leadsrelay -c "select version, description, success from flyway_schema_history order by installed_rank;"
```

## First local login and optional operator bootstrap

On a fresh database, configure the [local evaluation notices and email](docs/EMAIL_CONFIGURATION.md), then use **Register your business** on the login page. The random `Using generated security password` value that Spring may print during startup is framework development output; it is **not** a LeadsRelay frontend credential.

The legacy bootstrap endpoint is disabled unless you explicitly configure a private `BOOTSTRAP_SECRET` before startup. For local testing, use the same environment in a second PowerShell window. Replace the example identity and password as needed. Passwords must be between 12 and 200 characters, and the workspace slug must contain only lowercase letters, digits and hyphens.

```powershell
$bootstrapSecret = $env:BOOTSTRAP_SECRET
$headers = @{ 'X-Bootstrap-Secret' = $bootstrapSecret }
$body = @{
  workspaceName = 'Local Test Workspace'
  slug = 'local-test'
  email = 'admin@local.test'
  displayName = 'Local Administrator'
  password = 'LeadsRelayLocal!2026'
} | ConvertTo-Json

Invoke-RestMethod `
  -Method Post `
  -Uri 'http://localhost:8080/api/bootstrap' `
  -Headers $headers `
  -ContentType 'application/json' `
  -Body $body
```

Open `http://localhost:4200` and sign in with the exact email and password supplied in the request (`admin@local.test` and `LeadsRelayLocal!2026` in this example). An operator may use the same verified email and password to bootstrap another workspace; this adds a membership to the existing identity. New invitations are delivered by email. Use Mailpit for development. See [Phase 2 IAM design](docs/phase-02-iam.md) and [Phase 2 progress](docs/PHASE_2_PROGRESS.md).

### Optional demo data for Phases 1–9

For broader local UI testing, enable the explicit demo seeder for one backend start:

```powershell
$env:DEMO_SEED_ENABLED = 'true'
$env:DEMO_SEED_PASSWORD = 'LeadsRelayDemo!2026'
$env:OUTBOUND_DISPATCH_ENABLED = 'false'
Set-Location C:\codes\LeadsRelay\backend
.\mvnw.cmd spring-boot:run
```

The idempotent seed creates the `LeadsRelay Demo` workspace, four role-based users, nine leads across two teams, assignments, notes, follow-up tasks, reminders, commission examples and three simulated WhatsApp conversations including two with delivered outbound history. Sign in with `admin@demo.local` and `LeadsRelayDemo!2026`. The simulated connection is not live Meta evidence and must never be used with outbound dispatch enabled. See the [local demo seed guide](docs/local-demo-seed.md) for all users, contents, verification and reset instructions.

## Tests and builds

Docker must be running because the backend integration test creates a disposable PostgreSQL container.

```powershell
Set-Location C:\codes\LeadsRelay\backend
.\mvnw.cmd clean verify

Set-Location C:\codes\LeadsRelay\frontend
npm ci
npm run lint
npm test
npm run build
```

No Meta credential is needed for fixture-backed local tests or CI. A live inbound or outbound check needs the server configuration and authorised test asset described in [Phase 8 WhatsApp Cloud API setup](docs/phase-08-whatsapp-cloud-api.md) and the [Phase 9 pilot runbook](docs/phase-09-whatsapp-outbound-pilot.md). Deployment secrets belong in the deployment platform or GitHub environment secrets, never in the repository, fixtures, logs or evidence. For Facebook Instant Forms, follow the [Page setup and API guide](docs/FACEBOOK_LEAD_ADS_SETUP.md), [mapping guide](docs/FACEBOOK_FORM_MAPPING.md), [troubleshooting guide](docs/FACEBOOK_LEAD_ADS_TROUBLESHOOTING.md) and [Phase 10 verification report](docs/PHASE_10_PROGRESS.md).

## Database changes

Create a new immutable, versioned file under `backend/src/main/resources/db/migration`. Do not edit an applied migration. Hibernate automatic schema creation/update is disabled. The migration chain through `V29` covers IAM, sales, work, inbox, channel integrations, workspace settings, service eligibility, escalations, custom fields, pipelines, persistent routing state, reporting, business onboarding, platform administration, subscriptions, billing, gateway collections and website acquisition.

Run the backend suite with Docker available to check clean installations and upgrades on isolated PostgreSQL Testcontainers databases.

```powershell
Set-Location backend
.\mvnw.cmd verify
```

Back up the target database before upgrading. Verify Flyway reports V21 applied and no pending migrations on restart. Keep the existing database volume intact. See the [rollout and rollback notes](docs/PHASE_13_PROGRESS.md#rollout-and-rollback).

## Troubleshooting

- Port busy: local PostgreSQL uses host port `55432` by default to avoid common `5432`/`5433` conflicts. Find a process with `Get-NetTCPConnection -LocalPort 55432,8080,4200 -ErrorAction SilentlyContinue`. Stop the owning process or change `POSTGRES_PORT`, `BACKEND_PORT`, or run `npm start -- --port 4201`. Keep `DATABASE_URL` consistent when changing the database port.
- PostgreSQL not ready: run `docker compose ps` and `docker compose logs postgres`; wait for the health state before starting the backend.
- Migration failure: run `docker compose logs postgres` and restart the backend with `-Dspring-boot.run.arguments=--logging.level.org.flywaydb=DEBUG`. Fix the new migration; never enable ORM auto-update or manually alter a shared schema.
- Java error: confirm `java -version` reports 21 and set `$env:JAVA_HOME` to the JDK directory (for example `C:\Program Files\Java\jdk-21`, not `C:\Program Files\Java\jdk-21\bin`).
- Node error: `node --version` must satisfy Angular's supported range. Reinstall Node 22 LTS or 24 LTS, then rerun `npm ci`.
- Login rejected on a fresh database: complete [registration and verification](docs/BUSINESS_REGISTRATION_GUIDE.md) or use the optional bootstrap procedure. Do not use Spring's generated development password.
- Demo login rejected: confirm the seed log contains `demo.seed.ready`, use the configured `DEMO_SEED_PASSWORD`, and restart the normal backend after changing seed settings.
- `HikariPool` thread-starvation or clock-leap warning after the computer sleeps: check `/actuator/health`. If the API and database are `UP`, the warning is informational; otherwise restart the backend.

See [Meta readiness](docs/phase-01-meta-readiness.md), [Phase 1 progress](docs/PHASE_01_PROGRESS.md), [Phase 8 WhatsApp Cloud API setup](docs/phase-08-whatsapp-cloud-api.md), and the [Phase 9 pilot runbook](docs/phase-09-whatsapp-outbound-pilot.md).

