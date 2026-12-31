# Phase 16 · Subscriptions, billing and entitlements

LeadsRelay now provisions a commercial contract when an owner verifies a business. Administrators can compare published offers, view capacity, preview changes, manage billing details, submit payment evidence and download invoices. The platform portal manages plans, subscribers, decisions, adjustments and revenue reporting.

## Start here

- [Test and run locally](BILLING_TESTING_GUIDE.md) covers the trial, local sandbox, manual settlement, recovery and demo scenarios.
- [Architecture and rollout](BILLING_ARCHITECTURE.md) covers the tenant boundary, migration, jobs, analytics definitions and deployment checks.
- [Lifecycle](SUBSCRIPTION_LIFECYCLE.md) specifies product policy, including exact proration and the effect of delayed settlement.
- [Entitlements](FEATURE_ENTITLEMENTS.md) describes the catalogue, overrides, quota triggers, retention and replay.
- [Payment providers](PAYMENT_PROVIDER_INTEGRATION.md) covers verification, evidence, idempotency and external gateway requirements.
- [Delivery log](PHASE_16_PROGRESS.md) separates test results from remaining work.

## Initial offers

| Offer | Monthly USD | Annual USD | Users | Leads per UTC month | Channel assets | Additional capabilities |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| Free | 0 | 0 | 2 | 100 | 1 | CRM, manual capture, contacts, inbox, channel connectors, handover, notes, tasks, reminders, audit and basic reports |
| Starter | 19 | 228 | 5 | 1,000 | 2 | Collaboration, custom pipelines and fields, CSV |
| Professional | 49 | 588 | 15 | 5,000 | 5 | Automatic routing, advanced and commission reporting, priority support |
| Enterprise | Quote | Quote | Unlimited | Unlimited | Unlimited | Dedicated support and custom contracts |

The initial annual discount and tax rate are zero. There is also a private Legacy version for existing and operator-bootstrap businesses. Support flags describe service eligibility. They do not provision help desk infrastructure.

## Administration

Open **Administration → Billing & Subscription** at `/billing`. During setup, the owner can use **Compare plans** and return to onboarding. Use **Review & pay** or **Invoices → Pay now** for payment. Administrative workspace suspension still follows the Phase 15 status screen. A billing hold leaves recovery accessible to the workspace administrator.

Open **Platform administration → Subscriptions & billing** at `/platform/billing` after password and authenticator verification. The workspace administrator role grants no operator privileges. Use the existing [operator runbook](PLATFORM_ADMIN_GUIDE.md).

1. **Settings** controls the default plans, global trial length, grace period, issuer, invoice prefix, annual discount, currency codes, tax percentage, methods, instructions, sales contact, warning percentages and reminder days. Keep the default plans active. Add a zero monthly price to the free plan before enabling another currency.
2. **Plans** supports creation, draft saves, publication, comparison, effective windows, deactivation and permanent archive. Use an uppercase code. Rank orders cards and identifies lower tiers. Set visibility for self-service. A positive plan trial duration permits selection as the default trial. The global trial duration determines the registered business's term. Set it to zero to start new accounts on Free. Auto annual writes the discounted annual amount at publication. Empty prices require a quotation.
3. **Subscriptions** supports business, owner, plan and plan version searches. Select an account, review its resource usage and contract history, and preview the selected offer. Use a negotiated price for a private quote or 0 for complimentary access. **Schedule** requests the current period boundary. Hold and restore apply independently of workspace lifecycle. Enter a reason for sensitive changes.
4. **Invoices** supports search by number or business, currency, dates and status. Review snapshots and download a PDF. Use credits against remaining balances. **Payments** supports evidence review, approvals, rejections, reconciliation and recording refunds or reversals.
5. **Analytics** separates recurring contract value from payments. Select a range for period metrics. Use plan or capacity links to open matching subscriptions.

## HTTP reference

Use the existing LR_SESSION cookie, browser origin protection and JSON error envelope. A workspace caller must be an active member with an eligible business lifecycle. Only the administrator can use the workspace billing API except the entitlement summary. Normal failures use 400 for invalid input, 402 for commercial restrictions, 403 for insufficient authority, 404 for unrelated records and 409 for conflicting transitions. Examples include FEATURE_NOT_INCLUDED, USAGE_LIMIT_REACHED, TRIAL_EXPIRED, SUBSCRIPTION_SUSPENDED, INVALID_SUBSCRIPTION_TRANSITION and INVOICE_ALREADY_PAID. A 402 capacity error includes metric, used, limit and remaining. Read usage for the next reset.

All business routes are relative to `/api/workspaces/{wid}/billing`.

| Method | Path | Result or body |
| --- | --- | --- |
| GET | base path | Combined data for the six business tabs and the recovery queue |
| GET | /entitlements | Status, hold, trial and grace dates, display name, effective flags and limits |
| GET | /plans, /subscription, /usage, /profile, /invoices, /payments | Individual sections |
| PUT | /profile | legalName, tradingName, email, address, country, taxId, registration and currency |
| POST | /changes/preview, /changes | plan version UUID in plan, cycle, currency and current subscription revision. The server derives the amount |
| POST | /subscription/{action} | CANCEL, REACTIVATE or ABANDON |
| POST | /blocked/{id} | Request a checked replay |
| GET | /invoices/{id}, /invoices/{id}/pdf | Snapshot or PDF |
| GET | /payments/{id}, /payments/{id}/evidence | Scoped payment status or protected download |
| POST | /manual-payments | Multipart invoice, reference, method, amount, currency, date and optional proof |
| POST | /checkout, /sandbox/{paymentId} | Local checkout then a simulated event with UUID key and outcome |

Platform routes are relative to `/api/platform/billing`. Reads use the existing 30-minute MFA window. Changes and evidence require MFA within five minutes.

| Method | Path | Purpose |
| --- | --- | --- |
| GET | /catalog | Versions, drafts, feature catalogue and settings |
| POST | /plans | code, revision, action, terms, starts, ends, reason |
| PUT | /settings | revision, config and reason |
| GET | /subscriptions, /payments, /invoices | q, status, currency, start, end and zero-based page of 25. Dates use workspace registration, payment submission or issue time |
| GET | /analytics | Optional inclusive start and end in YYYY-MM-DD |
| GET | /{wid}/details | Contract history, overrides, usage, invoices and payments |
| POST | /{wid}/subscription | PREVIEW, CHANGE, SCHEDULE, EXTEND, CANCEL, REACTIVATE, SUSPEND or RESTORE. Include selection, days or reason as applicable |
| POST | /{wid}/overrides | key, integer value, optional starts and ends, reason |
| POST | /{wid}/payments/{id} | APPROVED or REJECTED in action, plus reason |
| POST | /{wid}/adjustments | UUID key, invoice, optional payment, kind, amount and reason |
| GET | /{wid}/payments/{id}/evidence, /{wid}/invoices/{id}/pdf | Protected operator downloads |

No external payment callback is registered. There is no production gateway configured. This repository does not generate an OpenAPI specification.

## Suggested commits

- Add V27 contracts, immutable offers, entitlements and quota metering
- Integrate onboarding, subscription restrictions and durable channel recovery
- Add invoice snapshots, settlement, operator actions, analytics and scheduled jobs
- Build business and operator billing pages and subscription-aware navigation
- Verify commercial journeys and document rollout and reconciliation

Review changes together before deploying. The next phase should pilot a chosen payment gateway against a provider test account with signed event verification and reconciliation before enabling real collection.
