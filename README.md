# LeadsRelay

LeadsRelay is an independent lead-management product for service providers. This repository currently contains the Phase 1 engineering foundation and Meta readiness documentation; lead capture, identity and roles, routing, shared inboxes, webhooks, and live messaging are intentionally deferred.

## Implementation defaults

Because the repository began with requirements only, Phase 1 uses a single repository with Java 21, Spring Boot 3.5.16, Maven 3.9.12 (wrapper), Angular 21, Node.js 22, PostgreSQL 17.7, Flyway, Docker Compose, and GitHub Actions. `backend/` and `frontend/` are independent application shells. Database migrations are the sole schema authority.

## Windows PowerShell setup

Prerequisites: Git, JDK 21, Node.js 22.12 or newer (Node 24 is also supported by Angular 21), npm 10+, Docker Desktop with Compose v2, and PowerShell 7. A global Maven installation is not required.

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

It returns HTTP 200 with top-level `status` and the `db` component equal to `UP`. `Invoke-RestMethod http://localhost:8080/actuator/flyway` should list `V1` with state `SUCCESS`. Check PostgreSQL independently with:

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

No Meta credential is needed locally or in CI. CI uses a separate ephemeral PostgreSQL service and GitHub-provided runner credentials only. Future deployment secrets must be stored in the deployment platform or GitHub environment secrets, never committed or printed.

## Database changes

Create a new immutable, versioned file under `backend/src/main/resources/db/migration`. Do not edit an applied migration. Hibernate automatic schema creation/update is disabled. `V1` creates only an `application_metadata` marker; product domain tables are deferred to their implementation phases.

To prove repeatability against a fresh local database, remove only the named development volume and restart:

```powershell
docker compose down
docker volume rm leadsrelay_leadsrelay-postgres
docker compose --env-file .env up -d postgres
```

This deletes local development data. Start the backend twice and inspect `/actuator/flyway`; the second start should report `V1` as applied with no pending migration.

## Troubleshooting

- Port busy: local PostgreSQL uses host port `55432` by default to avoid common `5432`/`5433` conflicts. Find a process with `Get-NetTCPConnection -LocalPort 55432,8080,4200 -ErrorAction SilentlyContinue`. Stop the owning process or change `POSTGRES_PORT`, `BACKEND_PORT`, or run `npm start -- --port 4201`. Keep `DATABASE_URL` consistent when changing the database port.
- PostgreSQL not ready: run `docker compose ps` and `docker compose logs postgres`; wait for the health state before starting the backend.
- Migration failure: run `docker compose logs postgres` and restart the backend with `-Dspring-boot.run.arguments=--logging.level.org.flywaydb=DEBUG`. Fix the new migration; never enable ORM auto-update or manually alter a shared schema.
- Java error: confirm `java -version` reports 21 and set `$env:JAVA_HOME` to the JDK directory (for example `C:\Program Files\Java\jdk-21`).
- Node error: `node --version` must satisfy Angular's supported range. Reinstall Node 22 LTS or 24 LTS, then rerun `npm ci`.

See [Meta readiness](docs/phase-01-meta-readiness.md) and [Phase 1 progress](docs/PHASE_01_PROGRESS.md).

