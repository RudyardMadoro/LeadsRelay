# Phase 13 delivery report

Workspace configuration and automatic lead routing are implemented locally. The backend and frontend suites passed. The acceptance evidence below is automated. Live Meta traffic, a deployment on a customer database and a manual UI walkthrough were outside this verification run.

## 1. Initial gap assessment

The earlier phases already provided cookie sessions, workspace roles, scoped lead access, teams, service records, a single primary owner with collaborators, transfer and claim operations, the activity timeline, reminders, a shared inbox and four deduplicated Meta connectors. V12 stored custom definitions and answers for Facebook forms. Sales transitions still depended on fixed categories, settings were fragmented, and intake had no shared rule evaluator, persistent rotation or availability and escalation policies.

The implementation extended those records and workflows in three steps. First came workspace configuration and service coverage, then configurable fields and sales stages, then the common routing transaction and its UI. This addresses CFG-01 through CFG-04, OWN-01 through OWN-05, PIPE-01 and PIPE-02, TASK-03 and closed-lead handling from LEAD-06. The [requirements](LeadsRelay_Requirements_v1.0.md) and existing handover model informed the tests for AT-05, AT-06, AT-09 and AT-12.

## 2. Implemented functionality

Each workspace can configure business details, teams and service coverage, lead fields, sales pipelines, queue defaults, routing rules, availability, reminders, channels and reopening. Configuration is versioned. An administrator can test draft rules, inspect prior revisions and review decisions against lead activity. Existing workspaces start with automatic routing off. A change to configuration never triggers a bulk reroute.

## 3. Backend changes

- Spring services `WorkspaceSettings`, `ServiceCatalogue` and `ConfigHistory` use the existing IAM and audit infrastructure. Service eligibility also applies to manual ownership.
- `LeadFields`, `PipelineConfiguration` and `PipelineService` validate typed answers, applicability, stage graphs, entry requirements, retirement mappings, outcomes and reopening. Incomplete inbound records remain available for correction.
- `RoutingCatalog`, `RoutingRules`, `RoutingPlanner` and `RoutingService` separate validated configuration, matching, target selection and persistence. Manual creation and the existing provider paths converge after identity and field handling.
- `LeadService` applies primary ownership and handover, preserving collaborators and task assignees. `WorkService` extends in-app reminders with assignment and threshold alerts. Channel checks apply to intake and outbound processing. No new customer messaging automation was introduced.

## 4. Frontend changes

Angular and Mantis now provide a guarded Workspace settings route, searchable selectors, typed field editors, draggable stages and rules, a stepped routing editor, preview, configuration history, rule revisions and scoped availability controls. Intake, lead detail, lists, boards, queues and reminders consume workspace configuration. The sales screens expose missing answers, eligibility, waiting times, routing explanations and confirmed rerouting. Workspace timezone information comes from the session. See [frontend architecture](FRONTEND_ARCHITECTURE.md).

## 5. Database migrations

| Migration | Purpose |
| --- | --- |
| [V19](../backend/src/main/resources/db/migration/V19__workspace_settings_and_coverage.sql) | Workspace preferences, queue references, channel settings, service coverage, membership pauses, escalation policies and durable lead alerts. |
| [V20](../backend/src/main/resources/db/migration/V20__configurable_pipelines_and_lead_fields.sql) | Workspace pipelines and stages, stable categories, transitions, retirement mappings, field constraints and backfill of existing lead stages. |
| [V21](../backend/src/main/resources/db/migration/V21__automatic_routing.sql) | Ordered rules, immutable revisions and decisions, persistent rotation state, idempotency and retry records. |

### Rollout and rollback

1. Back up PostgreSQL and verify the restore procedure. Rehearse against an isolated copy. Record lead, open assignment, task and conversation counts and representative history before upgrading.
2. Apply the immutable Flyway chain with the matching backend. Confirm V19 through V21 succeeded. Compare counts, check the seeded Sales pipeline, prior outcomes and links, and verify no pending migrations after restart. Deploy the matching frontend.
3. Check the timezone, currency, team membership, service defaults and lead access. Preview saved rules with intake and fallback samples before enabling automatic routing. Keep the webhook and reminder workers running for retries and alerts.
4. To stop new automatic assignments, switch off routing. Preserve ownership, decision history and cursor rows. A binary downgrade requires a reviewed compatibility migration or a coordinated restore with reconciliation of new business records. Keep existing volumes and applied migrations intact.

## 6. API changes

All workspace paths use `/api/workspaces/{wid}`. The [settings API](WORKSPACE_CONFIGURATION.md#settings-api) covers `/settings`, `/settings/services`, `/settings/availability`, `/settings/history`, team assignments, eligible recipients and reminders. [Lead configuration](WORKSPACE_CONFIGURATION.md#lead-configuration-api) covers `/settings/lead-schema`, fields, pipelines, intake, search, board, answers and stage actions. [Routing endpoints](AUTOMATIC_ROUTING.md#api-and-access) cover fields, rule CRUD and versions, ordering, preview, history, reroute and unassigned filters. `GET /api/auth/me` exposes the workspace timezone. Configuration and sales writes reject stale versions.

## 7. Permission changes

The nine added grants are `VIEW_SETTINGS`, `MANAGE_CONFIGURATION`, `MANAGE_FIELDS`, `MANAGE_PIPELINES`, `MANAGE_ROUTING`, `MANAGE_AVAILABILITY`, `PREVIEW_ROUTING`, `REROUTE_LEADS` and `VIEW_ROUTING_HISTORY`. Existing sales and audit grants still apply. An administrator needs explicit sales access for sales records. Managers are scoped to their teams and representatives retain their lead visibility limits. See the [role table](WORKSPACE_CONFIGURATION.md#permissions).

## 8. Routing and concurrency

The first enabled matching rule determines the strategy. An unavailable target uses fallback immediately. An unmatched lead goes to intake. Both can ultimately use the workspace queue. An explicit eligible owner takes precedence. A subsequent message, replay or ordinary edit does not change the owner. Rerouting requires confirmation, reason, version and permission.

PostgreSQL locks the lead and the relevant workspace rotation row. Team rules share a team cursor. A selected-member pool belongs to its rule. The planner walks eligible membership IDs in stable order, wrapping and skipping paused or inactive members. Assignment, owner alert, timeline, decision and rotation advance commit together. A savepoint protects captured leads from routing write failures. Pending retries check the lead again under lock. Provider deduplication, manual idempotency and one initial decision per lead prevent double rotation. Preview reads the same evaluator without writing. See [persistence and recovery](AUTOMATIC_ROUTING.md#persistence-concurrency-and-recovery).

## 9. Automated tests

| Final run | Passed | Failed | Errors | Skipped |
| --- | ---: | ---: | ---: | ---: |
| Maven verification with PostgreSQL 17.7 Testcontainers | 201 | 0 | 0 | 0 |
| Angular in Chrome Headless 158 | 136 | 0 | 0 | 0 |

The routing integration suite created 90 distinct leads concurrently through two Spring contexts sharing PostgreSQL. Three eligible representatives received 30 each. Replaying all 90 preserved the distribution and turn count. A fresh application context resumed the rotation. Tests also exercised a failed assignment and retry, concurrent edits, competing claims, changes to availability and membership, and independent property and training workspaces.

Channel tests used fixtures and mocked providers. Migration tests covered fresh databases and a populated V8 schema upgraded through V21, including retained task, reminder, conversation and message links. No developer or production database was reset. Earlier frontend mocks were updated for the lead schema request. A Messenger fixture now allows bounded worker polling across batches before checking the same profile assertions.

## 10. Builds and reproduction

The Spring Boot JAR was packaged successfully. Angular lint passed and the production build succeeded in `frontend/dist/leadsrelay-frontend`. Use Java 21, Docker, Node 24, the locked frontend dependencies and Chrome. From the repository root in PowerShell run the following commands.

```powershell
Push-Location backend
.\mvnw.cmd verify
Pop-Location
Push-Location frontend
npm ci
npm run lint
npm test
npm run build -- --configuration production
Pop-Location
```

The recorded Maven run used `-o` with cached dependencies. Omit that option for the first dependency download. The frontend commands use the local Angular CLI.

## 11. Manual acceptance walkthrough

Use two isolated test workspaces with synthetic customers, a sales-enabled administrator, a scoped manager and three representatives. Keep live outbound dispatch disabled and use the connector fixtures for provider checks. These boxes are deliberately open for the person performing the walkthrough.

- [ ] Start with routing off. Check historical leads, assignments, messages and tasks. Verify creator ownership on ordinary manual capture. Save a timezone and currency in one workspace and confirm the other is unchanged.
- [ ] Create a Renovations service and a Harare team with three eligible representatives. In the other workspace configure Cloud computing and Cloud admissions. Confirm neither workspace offers the other's targets, fields or services.
- [ ] Create a site visit date required at qualification. Duplicate Sales, choose the service default and configure a stage. Capture an incomplete fixture, verify the review indicator, then supply the date and advance. Rename the field, retire an occupied stage with a mapping and inspect the history. Check Lost and reopening.
- [ ] Add an overlapping pair of rules with the Harare rotation first. Preview twice, verify no new lead or alert, then enable routing and create four distinct matching leads. Check the fourth returns to the first owner. Replay a fixture and inspect the recorded decision.
- [ ] Pause one representative and confirm their old work stays available. Pause the whole pool, check fallback and verify the second rule did not run. Use an unmatched sample to check intake. Race two permitted claims and check only one primary owner exists.
- [ ] Add a collaborator, note and open task. Confirm rerouting requires a reason. Verify the new owner can see existing activity, the task retains its assignee and the former owner's access follows their remaining grants. Edit the rule and confirm the earlier explanation remains unchanged.
- [ ] Set short unassigned and first-response thresholds. Run the reminder job twice and check each eligible recipient sees one alert. Claim the lead. Use the mocked outbound tests for accepted replies and receipt-only events. Verify closure suppresses stale alerts.
- [ ] Check denial of restricted settings for a representative, limited manager availability controls, simultaneous edit conflicts, narrow layouts, keyboard actions and unsaved-change prompts. Inspect configuration history and switch routing off.

## 12. Outstanding verification and limits

- The tests establish application behavior with local PostgreSQL and provider fixtures. A full browser walkthrough, live Meta verification and deployment rehearsal against the intended database remain open.
- Campaign matching depends on supplied IDs or names. There is no external campaign catalogue. Queues reuse workspace and team records. A selected-member rotation is scoped to one rule.
- The first-response clock observes accepted outbound sends recorded by LeadsRelay. Calls, email and responses outside the application are invisible. Escalations are in-app only.
- Individual leads retain the existing Won and Lost lifecycle and reopening policies. There is no distinct archive state for leads. Services, stages, fields, pipelines and routing rules have separate retirement or deactivation controls.
- Routing history presents up to 100 visible decisions. Configuration audit reads support offsets. A preview predicts the next turn only while membership and committed assignments stay unchanged.

## 13. Acceptance criteria

Checked items refer to implementation and automated evidence. The manual checks above are separate.

| Status | Criterion | Evidence |
| --- | --- | --- |
| ✓ | Workspace business settings | Settings API, version conflicts, timezone and Angular settings tests |
| ✓ | Custom lead fields across workflows | Typed validation, search, preserved answers, mapped and incomplete inbound records |
| ✓ | Multiple pipelines and configurable transitions | Service defaults, qualification, graph validation and occupied-stage mapping tests |
| ✓ | Rule management and priority | Rule editing, immutable versions, reorder, disabled and overlapping rules |
| ✓ | Five intake paths | Manual creation plus WhatsApp, Lead Ads, Messenger and Instagram fixtures |
| ✓ | Persistent and fair rotation | Concurrent 30/30/30 distribution, replay, rollback and restart |
| ✓ | Unavailable representatives excluded | Pause, restore, roster change and suspension cases |
| ✓ | Fallback queues retain leads | Unavailable targets, missing inputs, no match, failure and retry |
| ✓ | Existing ownership protected | Explicit owner, conversation continuity, replay, claim and handover checks |
| ✓ | Side-effect-free preview | Draft simulation and persisted state assertions |
| ✓ | Traceable decisions | Revision references, reasons, timeline and authorisation tests |
| ✓ | Reminders and escalations | Duplicate scheduler, policy revision, claim, owner change and accepted-reply tests |
| ✓ | Workspace isolation | Cross-workspace service, target, rule, preview and role checks |
| ✓ | Existing conversations, assignments and history preserved | Migration fixtures, transfer, activity and messaging regressions |
| ✓ | Migrations successful | Isolated clean installs and populated V8 through V21 |
| ✓ | Backend tests pass | 201 passed |
| ✓ | Frontend tests and production build pass | 136 passed, lint and production bundle successful |
| ✓ | Relevant regressions pass | Full suites including CRM, task, inbox and connector tests |
| ✓ | Documentation updated | [Workspace setup](WORKSPACE_CONFIGURATION.md), [routing](AUTOMATIC_ROUTING.md), README and existing architecture and API notes |

## 14. Suggested commit message

`feat: configure workspace sales pipelines and route new leads automatically`
