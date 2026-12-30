# Phase 14 testing

## Reproduce locally

Use Java 21, Docker Desktop with PostgreSQL 17.7 Testcontainers, the repository Maven wrapper, Node 24, the locked Angular dependencies and Chrome. Run with outbound dispatch disabled. Use the [local demo instructions](local-demo-seed.md) only on an isolated disposable database.

```powershell
Push-Location backend
.\mvnw.cmd "-Dtest=CommissionTests,ReportingIntegrationTests,DemoDataSeederTests,MigrationCompatibilityTests" test
.\mvnw.cmd verify
Pop-Location
Push-Location frontend
npm ci
npm run lint
npm test
npm run build -- --configuration production
Pop-Location
```

The implementation session used the local dependency caches, Maven offline mode and the project-local Angular CLI. For execution results see the [delivery log](PHASE_14_PROGRESS.md).

## Automated coverage

- ReportingIntegrationTests exercises the query definitions, sales and ledger summaries, workspace and team access, export denial and streaming beyond one result page, spreadsheet escaping, calendar offset changes, drill totals, empty cohorts, repeated stage visits, multiple conversations, unanswered and failed sends, SLA, overdue tasks, handovers and concurrent sale closure. It also probes the acquisition query with EXPLAIN ANALYZE on the small demo dataset.
- CommissionTests covers progressive boundaries, percentage rounding, service pricing, different currency scales, split conservation, duplicates and incorrect percentages. Integration cases include attribution after transfer, overlapping and inactive versions, manual authorisation, bulk approval, self-approval denial, adjustment retry, rejection, paid offsets and re-winning.
- DemoDataSeederTests runs the opt-in seed twice. MigrationCompatibilityTests upgrades a populated V8 schema and checks retained links. Existing pipeline, task, routing and webhook suites provide regression coverage.
- reports.component.spec.ts checks dashboard comparison rendering, loading, error recovery, empty and denied exports, chart drill-down, sorting, pagination state, filter reset, repeated filters, plan defaults and the approval request.

## Manual acceptance checklist

Use workspace-local dates covering the last 100 days for the demo. The following steps are for a person performing browser acceptance.

- [ ] Log in as the demo administrator. Open Dashboard and switch among Acquisition, Pipeline, Productivity and Operations. Compare one chart's table with its report. Select a channel, open a lead, then return with Back. Check mobile width, keyboard navigation, tooltips and refresh.
- [ ] Set a custom range, choose multiple channels and compare totals to the UTF-8 CSV. Inspect the matching report_export row. Try a title beginning with a formula character in a controlled test workspace and check the escaped CSV text before opening it.
- [ ] Move a lead forward, back and forward again. Compare current ageing and completed visits. Reopen a win. Check unknown history and zero denominators. Compare creation cohort conversion and period close outcomes.
- [ ] Inspect overdue tasks, one completed task, a transfer and an unanswered conversation. Shorten the SLA to 15 minutes. Confirm that unanswered items remain separate from the mean. Do not send a real message.
- [ ] Sign in as the demo manager. The Regional sales queue is outside the managed team. Review personal reports as both representatives. Verify restricted links, financial columns, exports and an invalid workspace ID.
- [ ] Enable commissions for the demo. Look for pending, approved and paid examples. Publish a fixed plan for a test service. Have A transfer to B, an administrator record Won and a manager transfer to C. Verify B retains sales credit and the earning. Disable personal visibility and confirm the register is denied after refresh.
- [ ] Test percentage, service prices and three tiers with enough opportunities to cross the second tier. Try shares totalling 99%, then 100%. Attempt approval as the beneficiary. Approve as a separate authorised user, record a payment, reopen and review the original and compensating entry. Check both reversal policies.
- [ ] Rehearse the migration on a backed-up staging copy. Compare counts, historical timestamps and default settings. Repeat the query plan check at expected tenant scale, including sales and large downloads. Verify backup restoration separately.
