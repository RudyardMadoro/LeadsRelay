# Phase 16 delivery log

## Assessment and plan

The Phase 15 workspace represents one business, with global users, scoped grants and a separate MFA-protected platform role. The existing JDBC transactions, Flyway schema through V26, durable signed webhook intake, reminder and notification workers, Clock, Mantis layout and Testcontainers suite provided the integration points. The repository had no subscriber payment gateway. The implementation sequence was contracts and metering, registration and existing operations, finance and recovery, business and operator screens, then verification and rollout.

## Checklist

Statuses are Not Started, In Progress, Implemented, Tested and Blocked. Tested indicates exercised paths, with boundaries of coverage below. Production approval is separate.

| Step | Status | Evidence |
| --- | --- | --- |
| 16.1 Assessment | Implemented | Tenant, role, lifecycle, channel and job boundaries mapped in [architecture](BILLING_ARCHITECTURE.md) |
| 16.2 Contracts | Tested | Clean PostgreSQL and populated upgrade to V27, retained Legacy access |
| 16.3 Catalogue | Tested | Publish two versions, retain old contract price, inspect new preview |
| 16.4 Entitlements | Tested | Workspace grants, trial terms, active and expired overrides, immediate activation without server caching |
| 16.5 Metering | Tested | Concurrent inserts for the last lead, roll over the UTC month, deny another seat while over limit |
| 16.6 Registration | Tested | Verified account, two launches, repeated provisioning, trial duration and disabled fallback |
| 16.7 Lifecycle | Tested | Expiry, plan changes, hold, renewal, grace deadline and restored service |
| 16.8 Existing features | Tested | CSV gating, invitation capacity, routing, reporting, work and channel regression suites |
| 16.9 Inbound | Tested | Durable blocked fixture, threshold notices, rollover and one successful replay. No live provider traffic |
| 16.10 Invoicing | Tested | PDF download, immutable snapshot, partial balance, credit and reversal |
| 16.11 Sandbox | Tested | Pending, failure, retry, duplicate and late outcomes, annual checkout through the SPA |
| 16.12 Manual payments | Tested | Rejection, excessive amount, currency mismatch, protected evidence, partial and duplicate approval |
| 16.13 Changes | Tested | Proration, downgrade excess, schedule, cancellation and withdrawal before the boundary |
| 16.14 Recovery | Tested | Concurrent job passes, one renewal invoice, grace expiry and settlement while held |
| 16.15 Business UI | Tested | Angular tests and mobile-width Chrome checkout, confirmation and downloaded PDF |
| 16.16 Platform UI | Tested | MFA, analytics and manual approval through the SPA, plan publication and review actions in Angular tests |
| 16.17 Analytics | Tested | Annual USD 228 adds USD 19 MRR, USD 228 ARR and USD 228 cash exactly once. Outstanding returns to its previous value |
| 16.18 Scheduled processing | Tested | Concurrency, warning deduplication, delayed worker boundaries, replay and mail queue tests |
| 16.19 Regression | Tested | Maven verify passed 238 tests. Angular production build, lint and all 168 Chrome Headless tests passed |
| 16.20 Guides | Tested | Local links checked across all seven guides. [Phase index and API](PHASE_16_SUBSCRIPTIONS_BILLING_ENTITLEMENTS.md), [ten acceptance scenarios](BILLING_TESTING_GUIDE.md), README and related guides |

## Release checks

An earlier run passed 237 backend tests, then Surefire timed out shutting down cached Spring contexts that attempted to replenish connections to stopped containers. The test configuration now permits zero idle connections. A fresh full run passed 238 tests with zero failures, errors or skips, completed shutdown and packaged the executable JAR. Additional checks cover rejected manual payments, balance and revenue deltas, and the interval between a scheduled paid change falling due and the worker processing it. During that interval, an unconfirmed upgrade cannot enlarge capacity.

A connected smoke test served the compiled Angular assets in headless Chrome with actual Spring API calls and a disposable PostgreSQL 17.7 database. It used only the generated local fixtures, no mail delivery and no outbound dispatch. At a 390-pixel viewport, the business owner selected annual Starter, confirmed a simulated payment and downloaded a PDF. A suspended account recovered through billing. The header withheld inbox and reminder requests during suspension. Both reads returned HTTP 200 after payment. A near-limit account showed 94 of 100 leads and submitted a transfer with a PDF. In a separate 1420-pixel browser context the operator passed MFA, opened Analytics, approved the transfer and published a USD 29 monthly offer. The original subscriber retained USD 19 per month and the new offer appeared on the comparison screen.

The connected walkthrough used a temporary local test harness. Repeat the steps from the [testing guide](BILLING_TESTING_GUIDE.md) for manual acceptance. The repository test sources use MockMvc, PostgreSQL Testcontainers and Angular HTTP testing. The desktop and mobile runs did not cover every UI combination. The ten-scenario table identifies service-level coverage.

## Remaining work

- Run the [deployment checklist](BILLING_ARCHITECTURE.md#deployment) with a representative restored backup, production-size data and configured SMTP. Confirm operational monitoring, tax policy, invoice layout, storage retention and evidence scanning.
- Real gateway and live channel certification require external accounts. The [provider guide](PAYMENT_PROVIDER_INTEGRATION.md) lists the gateway work. Local simulation and authorized manual review are the two implemented collection paths.
- The subscription uses one billing owner per workspace and the existing administrator roles, one subscription line per invoice and a single invoice allocation per payment. Separate finance roles, parent businesses and branch-level quota sharing would require further work.
- Review international invoice rendering for the required languages. The built-in PDF font has limited character coverage. Refund and reversal records document corrections and do not move money.
