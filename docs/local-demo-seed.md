# Local demo database seed

For Phase 16 use the [separate billing fixtures and sandbox guide](BILLING_TESTING_GUIDE.md). The older seed below uses Legacy access and does not simulate subscription events.

The demo seed provides representative, non-production data for manually exercising the implementation through Phase 14. It is an opt-in application runner rather than a Flyway migration, so ordinary development, test and production databases receive no sample records.

## Safety boundary

- `DEMO_SEED_ENABLED` defaults to `false`.
- The seeder refuses to run when `OUTBOUND_DISPATCH_ENABLED=true`.
- The WhatsApp connection, WABA, phone number, access token, customer numbers and provider IDs are simulated. They are not live Meta evidence.
- Keep outbound dispatch disabled in a seeded database. Enabling it later while the demo connection remains present is unsupported.
- Use the seed only in a disposable local database. Do not enable it in a shared, staging or production environment.

## Seed the local database

Start PostgreSQL first. Stop the normal backend if it is already running, add or change these values in the local `.env`, and then start the backend normally:

```dotenv
DEMO_SEED_ENABLED=true
DEMO_SEED_PASSWORD=LeadsRelayDemo!2026
OUTBOUND_DISPATCH_ENABLED=false
```

```powershell
Set-Location C:\codes\LeadsRelay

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

Wait for this message before signing in:

```text
demo.seed.ready workspace=leadsrelay-demo ... outboundDispatch=false
```

After the first successful run, `DEMO_SEED_ENABLED` may be returned to `false` and the backend restarted. Leaving it enabled is safe and does not duplicate sample domain records, but it resets the four demo account passwords to `DEMO_SEED_PASSWORD` and refreshes the simulated connection and conversation-window timestamps on every start.

## Demo users

All four accounts use the configured `DEMO_SEED_PASSWORD`.

| Email | Role | Intended check |
|---|---|---|
| `admin@demo.local` | Workspace administrator with delegated sales permissions | Full workspace, IAM, pipeline, audit, inbox and connection views |
| `manager@demo.local` | Sales manager for Johannesburg Sales | Managed-team queue and assignment scope |
| `rep.a@demo.local` | Sales representative | Assigned leads, overdue work and retained conversation access |
| `rep.b@demo.local` | Sales representative | Assigned proposal, collaboration and closed-window conversation history |

The default local password is `LeadsRelayDemo!2026`. Change it through `DEMO_SEED_PASSWORD` whenever the environment is accessible by anyone else.

## Seed contents

The `LeadsRelay Demo` workspace has:

- four active memberships and two teams including `Johannesburg Sales`;
- `Solar Installation` and `Business Fibre` services;
- nine leads across several months covering New, Contacted, Qualified, Proposal Sent, Won and Lost;
- an unassigned queue example, primary assignments and one collaborator;
- two internal notes, two open follow-up tasks, a completed follow-up and assignment reminders;
- three simulated WhatsApp Cloud conversations including one unanswered enquiry;
- three transfers, a reopening, two inactive example plans and pending, approved and paid register entries;
- consent evidence, one approved cached template, and two delivered outbound-history examples;
- one aggregate `DEMO_DATA_SEEDED` audit event.

Use a custom range spanning at least 100 days. Enable commission visibility from Reporting & plans in this disposable workspace to inspect the synthetic register. The plans remain inactive until revised. The sample records do not request payments or provider sends.

The connection is deliberately labelled **Demo WhatsApp (simulated)**. The reply composer should show that outbound dispatch is paused. Use the automated Phase 8/9 integration tests or authorised live-pilot runbooks for provider protocol evidence.

## Verify the seed

With the `.env` values imported, run:

```powershell
$env:PGPASSWORD = $env:POSTGRES_PASSWORD
psql -h localhost -p $env:POSTGRES_PORT -U $env:POSTGRES_USER -d $env:POSTGRES_DB -c @"
select w.slug,
  (select count(*) from workspace_membership m where m.workspace_id=w.id) members,
  (select count(*) from lead l where l.workspace_id=w.id) leads,
  (select count(*) from follow_up_task t where t.workspace_id=w.id) tasks,
  (select count(*) from conversation c where c.workspace_id=w.id) conversations,
  (select count(*) from outbound_send s where s.workspace_id=w.id) outbound_history
from workspace w where w.slug='leadsrelay-demo';
"@
```

Expected counts are four members, nine leads, three tasks, three conversations and two outbound-history rows.

The repeatability test is:

```powershell
Set-Location C:\codes\LeadsRelay\backend
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'
.\mvnw.cmd -Dtest=DemoDataSeederTests test
```

## Reset

Re-running the seeder is the normal way to restore missing seeded records without creating duplicates. To discard the entire local database and start completely fresh, follow the named-volume removal procedure in the root README. That operation deletes all local workspaces and data, not only the demo workspace.
