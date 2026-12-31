# Phase 17 delivery and verification

## Executive summary

This change adds a disabled-by-default hosted card and recurring collection path to Phase 16 billing. PostgreSQL remains the ledger. A provider adapter cannot activate an account by returning an HTTP success code. Verified subscription payments reuse invoice settlement, entitlements, history, notifications and role checks. Setup authorizations and provider refunds are tracked separately. No real merchant traffic, live charges or refunds were used during development.

## Milestones

Java class names refer to backend/src/main/java/com/leadsrelay/iam. Angular billing files are in frontend/src/app/features/billing. PG denotes PaymentGatewayTests, PP denotes PaymentPolicyTests, BJ denotes BusinessJourneyTests and UI denotes billing.component.spec.ts. Status reflects local evidence. External certification has its own gates.

| Step | Status | Implementation and relevant files | Verification evidence | Dependencies and open checks |
| --- | --- | --- | --- | --- |
| 17.1 | Assessed | [Implementation plan](PHASE_17_IMPLEMENTATION_PLAN.md) maps prior phases, gaps and risks | Repository, V27, CI and official contract review | Confirm merchant policy |
| 17.2 | Tested | V28__gateway_collections.sql, existing invoice and payment ledger, consent and unique claims | MigrationCompatibilityTests upgrade, clean PostgreSQL startup, PG terminal guard | Restore a representative merchant database |
| 17.3 | Tested | PaymentGateway, PaymentGatewayRegistry and PaymentPolicy | PG rejects missing strategy, wrong keys and environment change | One merchant per deployment |
| 17.4 | Mock tested | PaystackGateway, JDK HTTP, deadlines, charge authorization, verification and refunds | PG loopback requests and response mapping | Merchant TEST validation pending |
| 17.5 | Tested | GatewayController, PaymentCollections, PaymentVerification and InvoicePdf | PG checkout, resume authorization, receipt, replay, malformed evidence | Check live-site callback and hosted redirects in TEST |
| 17.6 | Tested | PaymentMethods and CredentialCipher | PG masked cards, replacement, key rotation, consent withdrawal and tenant checks | Validate issuer eligibility and setup return procedure |
| 17.7 | Tested | PaymentJobs and PaystackGateway signed inbox | PG timestamp, tamper, lease reclaim and replay tests | Test actual dashboard delivery and key rotation |
| 17.8 | Tested | PaymentCollections, PaymentJobs and SubscriptionService | PG simultaneous workers, annual renewal and lost response. PP calendar and DST | Load-test multiple deployed instances |
| 17.9 | Tested | PaymentPolicy, SubscriptionService, BillingStore and subscription.store.ts | PG failure, grace and recovery. PP decline classification and retry days | Merchant-specific network rules |
| 17.10 | Tested | PaymentService.allocate, SubscriptionService, existing EntitlementService and navigation.ts | BJ billing journey, PG feature activation, held recovery, failed upgrade and late success | Confirm contract decisions after exceptional settlement |
| 17.11 | Mock tested | PaymentRefunds, billing_adjustment and platform controls | PG concurrent reservations, adjustment once and dispute review | Confirm provider status progression and settlement reports |
| 17.12 | Mock tested | PaymentJobs, PaymentReview and PlatformPaymentsController | PG missing webhook, server verification, reversals and reconciliation | Size polling windows and review external exceptions |
| 17.13 | Tested | billing.component.ts and HTML, subscription.store.ts | UI checkout consent, result states, history, card masking, recovery permissions | Connected device and browser-return acceptance |
| 17.14 | Tested | CollectionReports and platform-billing.component.ts and HTML | PG report queries and fee arithmetic. UI dashboard and refund request | Reconcile against real provider statement before approval |
| 17.15 | Tested locally | BillingStore, BillingJob, PlatformEvents, NotificationWorker and Micrometer | PG unique notification, BJ outbox, MailpitTransportTests and sanitized logs | SMTP delivery and alert response drills |
| 17.16 | Local verification | PG, PP, BJ, migration, Angular, existing regression suites | See executed checks below and [acceptance matrix](PHASE_17_TESTING.md) | Provider and operational staging tests remain |
| 17.17 | Documented | [Local setup](../LOCAL_DEVELOPMENT.md), [OpenAPI](phase-17-openapi.yaml), [release checklist](PHASE_17_GO_LIVE_CHECKLIST.md) | Documentation, configuration and route review | Production release blocked on external sign-off |

## Executed checks

- Java 21 Maven wrapper clean verify passed 255 tests with no failures, errors or skips and packaged the executable Spring Boot JAR. Fresh PostgreSQL startup and the populated V8 upgrade reached Flyway V28. All 238 previous tests ran.
- After adding three further test cases, the focused PaymentGatewayTests and PaymentPolicyTests run passed 20 tests with no failures, errors or skips. The additional cases exercised an authenticated full refund and CSV export, HTTP timeout after acceptance, and legacy signature handling with downgrade protection. The 17 earlier payment tests appear in both runs.
- Angular production build, ESLint and 174 Chrome Headless tests passed, including six added payment UI tests.
- Compose configuration validated with .env.example. The OpenAPI 3.0.3 extension parsed locally and declared path parameters for all 23 route templates. All 106 checked local documentation references resolved. Git whitespace checks passed. No external API or PCI certification is implied.
- The first compile exposed conflicting HTTP imports. The first tenant denial assertion expected 403. The existing IAM contract deliberately returns 404 for a foreign workspace. Both issues were corrected before rerunning tests.

## Integration summary

- [Architecture](PHASE_17_PAYMENT_GATEWAYS.md) explains the provider registry, reservation, authorization vault, receipt, comparison and deployment boundary. The existing CRM webhook tables and entitlement rules stay independent.
- [Configuration](PHASE_17_PAYSTACK_SETUP.md) lists the flags, secret references, registered callback and webhook, ZAR publication and local test path. The existing Compose file hosts only PostgreSQL and Mailpit. Its services need no payment keys.
- [Collection policy](PHASE_17_RECURRING_COLLECTIONS.md) covers retry timing, entitlement recovery and cancellation. [Security](PHASE_17_PAYMENT_SECURITY.md) covers roles, raw signatures, credential rotation and PCI scope. [Reconciliation](PHASE_17_RECONCILIATION.md) covers comparisons, refunds and exceptional cases.
- Workspace routes extend /api/workspaces/{wid}/billing with invoice payment, payment verification, checkout resumption, receipts, payment methods, renewal consent and trial-end selection. The signed default endpoint is POST /api/webhooks/paystack. Platform actions and financial tables are under /api/platform/billing/collections. See the [route schemas](phase-17-openapi.yaml).

## Decisions and limits

Existing USD offers remain unchanged. ZAR prices require operator publication. The first adapter supports South African ZAR cards. It uses one isolated merchant environment per database, one invoice per allocation and one application-owned collection scheduler. Registration through a separate setup checkout costs R1.00 and requires an explicit operator refund to return it. Invoice checkout also supports saving an eligible card. Full and partial refunds leave access intact pending a separate decision. Dispute and reversal notifications create review cases. Manual resolution cannot silently release uncertain funds. Workspace history pagination is client-side. Platform exports cap at 10,000 records. Review high-volume performance and legacy calendar anchors before rollout.

## Approval boundaries

| Gate | Evidence |
| --- | --- |
| Local implementation | Gateway path, UI and documentation implemented against documented contracts |
| Automated verification | Local suites only. See the executed checks above |
| Paystack TEST integration | Unverified. No external merchant checkout or dashboard webhook was performed |
| LIVE merchant configuration | Unverified. No live credentials or settings were activated |
| Production readiness | Unverified. Complete [all release gates](PHASE_17_GO_LIVE_CHECKLIST.md) |

Recommended next phase is merchant TEST certification, staged load and recovery exercises, settlement reporting and operational sign-off before controlled rollout.

Suggested commits for manual review

1. `feat(billing): persist gateway attempts, authorizations and immutable payment evidence`
2. `feat(payments): verify Paystack checkout, renewals, refunds and signed events`
3. `feat(billing-ui): add secure checkout and platform collections reporting`
4. `test(payments): cover concurrency, recovery and tenant boundaries`
5. `docs(payments): document merchant setup, reconciliation and release gates`
