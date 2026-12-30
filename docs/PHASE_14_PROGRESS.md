# Phase 14 delivery log

## 14.1 Assessment and plan

The Angular dashboard reads an entire pipeline and computes figures locally. There is no chart dependency or reporting API. Reuse Mantis, workspace sessions, delegated grants, queue access, JDBC, Flyway, provider deduplication and effective-dated ownership. Keep CRM record access separate from aggregate access. Use server-side projections for cards, charts, detail and exports.

V1–V21 supply intake and first-touch attribution, configurable stage IDs, activity, assignment intervals, team queues, tasks and provider send status. Missing stage IDs, overwritten assignment reasons, promotions in place, external contact and pre-tracking sales credit limit reconstruction. Budget is an estimate. No reliable spend, FX, tag catalogue or business calendar exists.

Implement shared scopes and dates first. Add append-only sale snapshots and preserve assignment evidence. Build reports and dashboard queries without multiplying leads by messages or tasks. Add versioned plans, transactional earnings and audited actions. Connect Angular and CSV to the same projections. Validate upgrades, permissions, races, fixtures and both application suites.

## Implementation record

| Step | Delivery |
| --- | --- |
| 14.2 | Extend existing grants and session visibility. Apply workspace calendar dates, repeatable dimensions and access predicates in Spring. |
| 14.3 | Add effective assignment evidence, sale snapshots, plan revisions, ledger, decision history, audit storage and reporting views in V22 and V23. |
| 14.4 | Group one lead per first-touch source. Distinguish communication, intake and campaign attribution. |
| 14.5 | Separate current pipeline distribution from distinct stage reach and completed visits. Separate created cohorts from period outcomes. |
| 14.6 | Use the accepted human send and eligible inbound message for elapsed response. Compute task metrics on task rows. |
| 14.7 | Aggregate distinct representative participation, current ownership, close credit and transfers. Support scoped rankings and representative tabs. |
| 14.8 | Serve real cards, previous-period comparisons, operational lists and charts in Mantis. Retain inbox shortcuts at /sales-snapshot. |
| 14.9–14.11 | Add optional versioned plans, four pricing methods, attribution, currency-aware calculations, transactional ledger actions and register reports. |
| 14.12 | Reuse report projections for drill-down and cursor-backed CSV. Audit export outcomes and apply distinct field permissions. |
| 14.13 | Add indexes, scope tests, concurrent closing tests and a demo query plan probe. |
| 14.14 | Extend the opt-in seed, backend and Angular suites, API notes and manual acceptance checklist. |

## Change inventory

All Spring filenames below are relative to [the existing IAM and CRM package](../backend/src/main/java/com/leadsrelay/iam/).

| Area | Added files | Modified files |
| --- | --- | --- |
| Reporting | ReportPeriod.java, ReportScope.java, ReportSql.java, ReportService.java, ReportingSettings.java, ReportingController.java | IamService.java |
| Conversion and commissions | CommissionPlan.java, CommissionEngine.java, CommissionLedger.java | LeadController.java, LeadService.java, PipelineService.java |
| Database and demo | [V22](../backend/src/main/resources/db/migration/V22__reporting_and_commissions.sql), [V23](../backend/src/main/resources/db/migration/V23__lead_reporting_projection.sql) | DemoDataSeeder.java |
| Angular | [features/reports](../frontend/src/app/features/reports/) with reports.ts, reports.component.ts, HTML and SCSS, chart.component.ts, settings.component.ts and HTML | app.routes.ts, session.service.ts, navigation.ts, admin-api.service.ts, grants.component.ts, lead.models.ts, lead-detail.component.html, transition.component.ts and HTML |
| Tests | CommissionTests.java, ReportingIntegrationTests.java, reports.component.spec.ts | DemoDataSeederTests.java |
| Documentation | This file, [metrics and endpoints](REPORTING_METRICS.md), [commission management](COMMISSION_MANAGEMENT.md), [grants and downloads](REPORTING_PERMISSIONS.md), [testing](PHASE_14_TESTING.md) | README, frontend architecture and local seed instructions |

## Migration and recovery

1. Back up the intended PostgreSQL database and rehearse on an isolated restore. Inspect existing team queues, grants and timezones. Preserve the original migration checksums.
2. Apply the Flyway chain with the matching backend. V22 adds workspace defaults, an assignment insert snapshot trigger, append-only sales, plan and action history, earnings, audit rows, supporting indexes and response, visit and assignment views. V23 supplies a one-row-per-lead projection. No retrospective payment rows are created.
3. Check migration status, record counts, effective owners, conversation links and task IDs. Deploy the matching Angular build. Review aggregate and record grants separately. Confirm commissions are disabled before configuration.
4. For a business rollback, deactivate the affected plan or disable commissions. Reopen rules continue to protect prior awards. Retain snapshots, approvals and payments. A database downgrade requires a coordinated restore and reconciliation of intervening transactions. Never remove deployed migrations.

## Verification evidence

| Check | Result |
| --- | --- |
| Java 21 and PostgreSQL 17.7 Testcontainers | 215 passed across 30 suites, zero failures, errors or skips. Includes 12 reporting integration checks and two commission calculation tests. |
| Maven offline verify | Exit 0 and BUILD SUCCESS. Spring Boot produced backend/target/leadsrelay-backend-0.0.1-SNAPSHOT.jar. Surefire reached its 30-second test JVM shutdown timeout after all suites finished. The logs also show closed container connections during pool cleanup. This shutdown symptom appears in earlier Phase 13 logs. |
| Flyway | Empty installs through V23 and a populated V8 upgrade through V23 passed. No changes applied to a customer database. |
| Angular 21 in Chrome Headless 158 | 143 passed including seven Phase 14 tests. |
| Angular lint and production build | Both passed. Output in frontend/dist/leadsrelay-frontend. |
| PostgreSQL EXPLAIN ANALYZE | Channel count and mean response grouped on the small demo dataset took 0.619 ms in the final suite. This is a smoke check only. |
| Workspace review | 26 new and 18 modified files. Local documentation links and whitespace checks passed. No commit or push. |

See [reproduction commands and pending manual checks](PHASE_14_TESTING.md).

## Known limits and Phase 16

- Historical stage IDs, pre-tracking ownership, handover context and off-platform conversations can be absent. A current stage distribution shows occupied stages. Historical reach only includes stages backed by evidence.
- Sales performance uses creation cohorts and lifetime participation. A member's contacted and qualified totals describe leads they handled. They do not prove that member personally performed a contact or qualification. Earlier owner intervals do not grant current record access.
- An export streams synchronously. SQL aggregates can still need substantial database memory. One small acquisition plan cannot predict production latency. Check representative high-volume tenants, compare plans and monitor connection use before adding caches, rollups or delayed downloads.
- Commission defaults are one retained net award per opportunity and no self-approval. There is no retrospective calculation, external payment, currency conversion or advertising spend integration. Shared tier positioning and the treatment of reversals are documented in the plan guide.
- Browser tests exercise components in Chrome Headless. Live provider traffic, full interactive desktop and mobile walkthroughs, deployment and restoration on customer data are pending.
- Phase 16 priorities are pilot-scale workload validation, financial reconciliation review, stronger browser-session protections in the existing Spring security configuration, and historical team or activity snapshots if the pilot requires point-in-time reporting.

Suggested commit message

`feat: add scoped analytics, sales attribution, commission workflows and audited CSV exports`

