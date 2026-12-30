# Phase 15 delivery log

## 15.1 Assessment and implementation plan

V1–V23 and Spring JDBC implement a single workspace boundary, global Argon2 users, per-workspace grants, opaque cookie sessions, append-only workspace audit, teams, services, typed pipeline stages seeded by a trigger, routing, reporting, commissions and durable webhook and outbound queues. The four Meta integrations have distinct setup paths. Angular uses Mantis, route guards, a workspace selector and Karma. PostgreSQL tests use Testcontainers. No browser E2E runner, mail transport, password reset, public registration, platform role, MFA or lifecycle gate was found. Invitations currently return a token. Administrators need explicit sales grants. Scheduled work needs checks independent of HTTP authentication.

Keep workspace as the business and primary tenant. Keep drafts separate until verification. A future branch model can group workspaces without changing CRM foreign keys. Leave legacy verification and acceptance untouched. Keep platform privileges outside membership grants.

## Work plan and checkpoints

| Step | Work | Status |
| --- | --- | --- |
| 15.1 | Inventory, gap analysis and plan | Reviewed |
| 15.2 | Additive lifecycle migration and safe backfill | V24 backfill and V25 directory verified on clean and representative upgrade databases. V26 upgrade retains IDs, links and operational access. |
| 15.3 | Registration and identity handling | Draft, Argon2 and authenticated additional business path written |
| 15.4 | Verification and SMTP delivery | Digest-only outbox worker, cooldown and Mailpit configuration written |
| 15.5 | Atomic provisioning and progress | Concurrency, rollback and retry exercised by BusinessJourneyTests |
| 15.6 | Regional settings, catalogue, pipeline and routing | Onboarding API reuses catalogue, pipeline and routing commands |
| 15.7 | Invitations and channels | Scoped batch invitations, pre-launch acceptance, four cards and server-managed WhatsApp selection |
| 15.8 | Launch checks and navigation | Transactional launch, session projection and guards written |
| 15.9 | Independent platform privilege and MFA | Explicit provisioning, TOTP and session step-up written |
| 15.10 | Database aggregates and dashboard | V25 directory, cohort queries and Angular charts implemented |
| 15.11 | Directories and administration | Mantis directories, profile views, account actions and optimistic version checks tested |
| 15.12 | Lifecycle enforcement on requests and workers | Lifecycle checks, intake deferral and pending outbound block written |
| 15.13 | Settings and platform audit | Policy editor, versioned API, immutable events and audit views |
| 15.14 | Commercial extension point | Optional WorkspaceEntitlements check after IAM and lifecycle, no plans enforced |
| 15.15 | Clean and upgrade tests, regression, builds, guides and acceptance evidence | 227 backend and 157 frontend tests passed. Both builds, lint and upgrade checks passed |

Verification uses isolated PostgreSQL and controlled mail. The previous Phase 15 pilot priorities are preserved under Phase 16.

## Implementation report

* [Architecture assessment, HTTP reference, lifecycle and migration](PHASE_15_BUSINESS_ONBOARDING.md)
* [Register and launch a test business](BUSINESS_REGISTRATION_GUIDE.md)
* [Environment variables and SMTP testing](EMAIL_CONFIGURATION.md)
* [First platform administrator, demo data, metrics, suspension and reactivation](PLATFORM_ADMIN_GUIDE.md)
* [Future commercial design](FUTURE_SUBSCRIPTIONS_AND_BILLING.md)

Spring now uses registration drafts, a transactional notification queue, SMTP, workspace provisioning and owner-only setup. The server checks live account, membership and lifecycle state. Privileged operators use the ordinary session plus an independent grant and fresh TOTP. Platform SQL projects metadata and aggregates. It does not load customer records into the portal. Angular adds public registration, a guided setup, message-link handling, status-aware navigation and a separate Mantis portal. The new owner receives explicit sales permissions to support single-person operations. Existing role defaults stay unchanged.

## Reproduction

Use JDK 21, Docker with PostgreSQL 17.7 Alpine and Mailpit v1.27 images, Node 22.12+ and Chrome. The backend tests use Testcontainers and do not migrate the developer database. Run each Maven invocation to completion before starting another one against the same target directory.

```powershell
Set-Location C:\codes\LeadsRelay\backend
.\mvnw.cmd "-Dspring.test.context.cache.maxSize=2" verify
Set-Location ..\frontend
npm run lint
npm test
npm run build
```

The local verification used Maven with the existing offline repository and Angular CLI from node_modules. The smaller Spring context cache closes test pools sooner after each disposable container exits. The earlier Phase 14 log and an initial Phase 15 run both showed a Surefire shutdown timeout with the default cache. The isolated run with the reduced cache completed successfully. An overlapping compile also interrupted Spring class discovery during an early suite. Four affected inbox tests passed on the serial rerun.

## Release results

The final local Maven verify completed in 4:46. All 227 tests passed with zero skipped. Spring Boot packaged the executable jar. PostgreSQL 17.7 Testcontainers validated both an empty schema and representative data from V8 through V26. The real HTTP and SMTP test sent a verification email to an isolated Mailpit v1.27 container, checked the escaped HTML and plain text, confirmed no account was created on delivery and exchanged the token for a session.

The final Chrome Headless suite passed all 157 tests. Angular lint and the production build succeeded. Docker Compose configuration validation and Git whitespace checks passed. No migration was applied to the developer database, no live provider messages were sent and no deployment or Git commit was made.

## Scenario coverage

| Journey | Automated evidence |
| --- | --- |
| 1. Register, verify, configure, skip, launch and capture | BusinessJourneyTests.launchCaptureSuspendRestoreAndSwitch, MailpitTransportTests and WizardComponent form submission specs |
| 2. Invite manager and representative | BusinessJourneyTests.invitesBeforeLaunchAndApprovalGate verifies two intended recipients and one-time links |
| 3. Suspend a live workspace | Existing authenticated cookie denied on the next operational request in launchCaptureSuspendRestoreAndSwitch |
| 4. Reactivate without loss | The same test checks the preserved lead count and restored services after reactivation |
| 5. Deny tenant administrators platform access | Platform overview forbidden without the independent grant. Angular guard returns the denied route |
| 6. Switch workspaces and preserve isolation | SessionService checks cancellation and stale writes. BusinessJourneyTests checks unrelated owner rejection and separate lead counts |
| 7. Upgrade an existing business | MigrationCompatibilityTests uses historical contacts, a lead, task, reminder, connection and conversation |
| 8. Abandon and resume setup | A fresh login recovers step 5. Angular requests step 7 and disables launch for incomplete readiness |
| 9. Require manual approval | Launch remains blocked from operational use until a privileged approval |

Additional tests cover duplicate submissions, verification expiry, correction, retry after rollback, restricted pre-launch intake, delivery failure and cooldown, setting versions, CSRF origin checks, account lockout prevention and TOTP replay.

## Acceptance evidence

“Tested” indicates an automated assertion for the stated boundary. “Implemented” indicates code or documentation inspected without a complete external or interactive run. Tests are split across Spring HTTP, PostgreSQL, Mailpit and Angular Chrome suites. There is no existing standalone cross-browser E2E runner.

| Criterion | Status | Evidence |
| --- | --- | --- |
| Login registration entry | Implemented | AuthComponent link and public register route |
| Self-service registration | Tested | Wizard rendered form and BusinessJourneyTests |
| Administrator verification | Tested | MailpitTransportTests checks HTML, plain text, explicit exchange and cookie |
| Workspace provisioned once | Tested | Concurrent draft submission, consumed link, additional-business retry and rollback tests |
| Owner membership | Tested | Owner-only onboarding, non-owner denial and manual lead creation |
| Saved progress and resume | Tested | Fresh login reads step 5 and Angular resumes server progress |
| Regional settings | Tested | Region validation, configured ZAR and Africa/Johannesburg |
| Service setup | Tested | Save Sales service and use it for a new lead |
| Valid sales pipeline | Tested | Typed outcome and retired stage tests, pipeline integration tests |
| Assignment reuse | Tested | Sales rotation through RoutingCatalog and routing regression suite |
| Invitations | Tested | Manager and representative join before launch, replay denied, IAM resend and revoke tests |
| Additional business | Tested | Verified owner retry produces one additional business |
| Supported channel setup | Partial | Existing provider suites, four setup cards and assigned WhatsApp selector. Live authorization and delivery not exercised |
| Skip channels | Tested | Rendered steps 5–7 and launch without a connection |
| Solo launch | Tested | One owner captures a manual lead |
| Mandatory launch checks | Tested | Premature launch refused, validated launch replay returns one notification |
| Lead operations | Tested | BusinessJourneyTests plus LeadServiceIntegrationTests |
| Platform access | Tested | Grant independent of business role, password plus TOTP, replay denial, stale MFA and role guard |
| Real dashboard aggregates | Tested | Platform overview query against registered businesses and filtered active count |
| Business filtering | Tested | Server metadata projection and Angular filter requests |
| Registration monitoring | Tested | Directory requests and lifecycle projections. Time-based abandonment has no browser test |
| Approval | Tested | Pending access blocked until explicit approval |
| Suspension and reactivation | Tested | Stale action conflict, suspension, restoration and preserved lead |
| Existing session enforcement | Tested | Active session receives 423 and cannot relaunch, global revocation survives reactivation |
| Other workspaces remain accessible | Tested | Same identity selects an unaffected business |
| Platform audit | Tested | Versioned policy update appears in audit history |
| Business administrator denied | Tested | Spring API denial and Angular guard |
| Tenant isolation | Tested | Unrelated owner denied and no leads in second workspace |
| Legacy continuity | Tested | Representative V8 upgrade, link and active status checks, legacy IAM regression |
| Billing extension | Implemented | Optional WorkspaceEntitlements and commercial design, no charging |
| Migration validation | Tested | Clean Testcontainers databases and populated upgrade through V26 |
| Backend tests and build | Tested | Maven verify packaged the executable jar, 227 passed with zero failures, errors or skips |
| Frontend tests | Tested | 157 Chrome Headless tests passed |
| Frontend application build | Tested | Angular production build and lint passed |
| Documentation | Implemented | Linked guides, sample environment, CI migration check and README |

## Remaining checks and recommended Phase 16

1. Validate Meta app permissions, signed callbacks, production credentials and real asset ownership on approved test accounts. No live customer messages were sent. Check aged provider media during a long suspension. A dispatch already accepted upstream cannot be recalled.
2. Supply real policy URLs, document versions, sender identity, protected keys, support email and authenticated SMTP before enabling public traffic. Verify inbox placement, bounce handling and recovery procedures. SMTP has an ambiguous crash window after acceptance.
3. Run a complete browser-to-server pilot on phone and tablet and test assistive technology. The automated checks use rendered Angular forms with controlled HTTP and separate server journeys. No claim of a full device or live-provider run is made.
4. Logo upload and password recovery remain outside the current implementation. Service coverage is configured after acceptance. Optional rejection and archiving are absent. Legacy ownership review is manual. Pending drafts expire rather than preserving an unlimited historical signup cohort.
5. Pilot the workload and financial reconciliation checks retained from Phase 14. Validate shared-session protections behind the production proxy, historical team snapshots and rate limits under load before adding commercial enforcement.

## Suggested commits

* Add business lifecycle migrations and secure registration with SMTP verification
* Provision owner workspaces and guide service, pipeline, team and channel setup
* Enforce account and workspace state across IAM and background work
* Introduce MFA-protected platform administration and aggregate reporting
* Cover onboarding, mail, migrations and lifecycle journeys and document operations
