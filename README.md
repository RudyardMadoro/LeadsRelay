# LeadsRelay

LeadsRelay is an independent lead-management product for service providers. The current implementation includes workspace IAM, manual lead and pipeline workflows, assignment/handover, follow-up work, reporting foundations, a durable shared inbox, Phase 8 inbound capture, and Phase 9 durable WhatsApp replies and approved templates through the official WhatsApp Cloud API. Other Meta channels remain later-phase work.

## Implementation defaults

Because the repository began with requirements only, Phase 1 uses a single repository with Java 21, Spring Boot 3.5.16, Maven 3.9.12 (wrapper), Angular 21, Node.js 22, PostgreSQL 17.7, Flyway, Docker Compose, and GitHub Actions. `backend/` and `frontend/` are independent application shells. Database migrations are the sole schema authority.

## Windows PowerShell setup

Prerequisites: Git, JDK 21 with `JAVA_HOME` set to that installation, Node.js 22.12 or newer (Node 24 is also supported by Angular 21), npm 10+, Docker Desktop with Compose v2, and PowerShell 7. A global Maven installation is not required.

```powershell
git clone https://github.com/RudyardMadoro/LeadsRelay.git
Set-Location .\LeadsRelay
Copy-Item .env.example .env
docker compose --env-file .env up -d postgres
docker compose ps
```

Docker Compose reads `.env`. The backend reads the same named variables from the current process, so import the safe local file before starting it:

```powershell
Get-Content .env | Where-Object { $_ -and -not $_.StartsWith('#') } | ForEach-Object {
  $name, $value = $_ -split '=', 2
  Set-Item -Path "Env:$name" -Value $value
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

It returns HTTP 200 with top-level `status` and the `db` component equal to `UP`. `Invoke-RestMethod http://localhost:8080/actuator/flyway` should list the migrations through `V10` with state `SUCCESS`. Check PostgreSQL independently with:

```powershell
docker compose exec postgres pg_isready -U leadsrelay -d leadsrelay
docker compose exec postgres psql -U leadsrelay -d leadsrelay -c "select version, description, success from flyway_schema_history order by installed_rank;"
```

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

No Meta credential is needed for fixture-backed local tests or CI. A live inbound or outbound check needs the server configuration and authorised test asset described in [Phase 8 WhatsApp Cloud API setup](docs/phase-08-whatsapp-cloud-api.md) and the [Phase 9 pilot runbook](docs/phase-09-whatsapp-outbound-pilot.md). Deployment secrets belong in the deployment platform or GitHub environment secrets, never in the repository, fixtures, logs or evidence.

## Database changes

Create a new immutable, versioned file under `backend/src/main/resources/db/migration`. Do not edit an applied migration. Hibernate automatic schema creation/update is disabled. The migration chain through `V10` is the authority for the current IAM, lead, assignment, work, inbox, WhatsApp capture and outbound messaging schema.

To prove repeatability against a fresh local database, remove only the named development volume and restart:

```powershell
docker compose down
docker volume rm leadsrelay_leadsrelay-postgres
docker compose --env-file .env up -d postgres
```

This deletes local development data. Start the backend twice and inspect `/actuator/flyway`; the second start should report all migrations through `V10` as applied with no pending migration.

## Troubleshooting

- Port busy: local PostgreSQL uses host port `55432` by default to avoid common `5432`/`5433` conflicts. Find a process with `Get-NetTCPConnection -LocalPort 55432,8080,4200 -ErrorAction SilentlyContinue`. Stop the owning process or change `POSTGRES_PORT`, `BACKEND_PORT`, or run `npm start -- --port 4201`. Keep `DATABASE_URL` consistent when changing the database port.
- PostgreSQL not ready: run `docker compose ps` and `docker compose logs postgres`; wait for the health state before starting the backend.
- Migration failure: run `docker compose logs postgres` and restart the backend with `-Dspring-boot.run.arguments=--logging.level.org.flywaydb=DEBUG`. Fix the new migration; never enable ORM auto-update or manually alter a shared schema.
- Java error: confirm `java -version` reports 21 and set `$env:JAVA_HOME` to the JDK directory (for example `C:\Program Files\Java\jdk-21`).
- Node error: `node --version` must satisfy Angular's supported range. Reinstall Node 22 LTS or 24 LTS, then rerun `npm ci`.

See [Meta readiness](docs/phase-01-meta-readiness.md), [Phase 1 progress](docs/PHASE_01_PROGRESS.md), [Phase 8 WhatsApp Cloud API setup](docs/phase-08-whatsapp-cloud-api.md), and the [Phase 9 pilot runbook](docs/phase-09-whatsapp-outbound-pilot.md).

## Phase 2 local bootstrap and sign-in

Public registration is intentionally disabled. Set a non-default `BOOTSTRAP_SECRET`, start PostgreSQL and the backend, then atomically create a workspace and its first verified administrator:

```powershell
$headers = @{ 'X-Bootstrap-Secret' = $env:BOOTSTRAP_SECRET }
$body = @{ workspaceName='Acme'; slug='acme'; email='admin@acme.test'; displayName='Acme Admin'; password='replace-with-a-long-password' } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri http://localhost:8080/api/bootstrap -Headers $headers -ContentType application/json -Body $body
```

An operator may use the same verified email and password to bootstrap another workspace; this adds a membership to the existing identity. Start the Angular app and open `http://localhost:4200` to sign in, switch workspaces, manage members/teams/invitations and read audit events. The development invitation endpoint returns the one-time token in its response as a local mail sink. See [Phase 2 IAM design](docs/phase-02-iam.md) and [Phase 2 progress](PHASE_2_PROGRESS.md).

