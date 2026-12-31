# Phase 17 payment gateway architecture

LeadsRelay collects its own subscription fees. CRM sales and commissions remain separate. The modular Spring application uses JDBC, Flyway V28, the existing Clock, Java HTTP client and PostgreSQL transaction boundary. Angular uses workspace and platform billing. See the [OpenAPI routes](phase-17-openapi.yaml), [security model](PHASE_17_PAYMENT_SECURITY.md) and [verification record](PHASE_17_PROGRESS.md).

## Responsibilities

| Component | Authority |
| --- | --- |
| PlanCatalog, SubscriptionService, BillingJob | Prices and taxes, pinned contract, trial, calendar, prorated upgrade credit, scheduled changes and immutable invoice |
| IamService, PlatformSecurity | Active membership, workspace administrator, platform grant and fresh operator MFA |
| PaymentGatewayRegistry, PaymentGateway | Capability checks, selected provider and independent order, result, card, refund and event records |
| PaystackGateway | HTTP requests, signature verification, normalization, sanitized errors and timers |
| PaymentCollections, PaymentMethods | Committed reservations, hosted checkout, consent revision, masked methods and authorized collection |
| PaymentVerification, PaymentService.allocate | Verify remote evidence, allocate under the subscription lock, activate and issue a receipt |
| PaymentJobs, PaymentReview, PaymentRefunds | Durable event processing, polling, two-way comparisons, exceptions and reserved refund amounts |
| BillingQueries, CollectionReports | Workspace history and receipt PDFs, filtered platform tables, trends and safe CSV |
| BillingStore, NotificationWorker, PlatformEvents | Unique notification outbox, mail with a billing link, actor audit and failure metrics |

Manual review and the local simulator retain the Phase 16 PaymentProvider interface. Neither can supply a Paystack settlement event. CRM webhooks need channel assets and raw channel data. Financial intake keeps only a digest and routing fields. One merchant environment and selected gateway serve a database. Use different databases for TEST and LIVE.

## Hosted checkout

```mermaid
sequenceDiagram
    participant Admin
    participant API
    participant DB
    participant Gateway
    Admin->>API: Select plan, review invoice and accept terms
    API->>DB: Lock contract and reserve remaining balance
    DB-->>API: Commit payment, attempt and unique reference
    API->>Gateway: Initialize card checkout
    API-->>Admin: Validated hosted URL
    Admin->>Gateway: Complete hosted payment
    Gateway-->>API: Signed event or later status lookup
    Admin-->>API: Optional authenticated return
    API->>Gateway: Verify stored reference
    API->>DB: Lock, compare, allocate, activate, snapshot receipt and enqueue notice
```

Only the server chooses the price, email, currency, payment purpose and reference. A UUID Idempotency-Key is scoped to the workspace for checkout. A repeated key must match actor, purpose, invoice and accepted terms. Resume retrieves only the original actor's pending checkout. A browser return supplies a reference to locate an existing payment. The original verified result controls settlement. A user who returns to a different workspace can switch back and check Payments.

## Storage and transitions

V28 extends subscription with a billing anchor and suspension deadline, invoice with an automatic collection flag and billing_payment with provider environment, purpose, remote ID, fee and verification timestamp. A setup payment has no invoice and cannot change entitlements. Every invoice payment retains the existing tenant and currency foreign key. Only one pending gateway reservation per invoice and one pending setup per workspace can exist. The gateway ID is text to preserve large transaction identifiers.

Payment attempts start PROCESSING before dispatch. Hosted initialization sets INITIALIZED. A nonterminal provider response moves the attempt to PENDING. Connectivity loss or conflicting evidence yields UNKNOWN. Both retain the PENDING ledger reservation. Independent verification permits APPROVED, FAILED or CANCELLED. PostgreSQL guards terminal evidence. A paid invoice stays paid after a separate refund. The receipt is a frozen snapshot rendered on demand. Computed balances, credits and partial payments remain authoritative. Changes to an invoice under remote verification are blocked. The encrypted card vault, consent history in the audit log, verification receipts, payment events, webhook inbox, refunds, review queue and scan cursor survive process restarts.

## Future providers

For Stripe or another provider, implement PaymentGateway in its own adapter and declare only supported capabilities. Normalize hosted sessions to a stored reference and validate the signed event with that provider's own raw-body rules. Define merchant currency, minimum, customer matching, charge permissions, native idempotency and refund semantics. Add independently tested credentials and allowlisted origins. An adapter using provider-managed schedules needs an explicit schedule owner and migration of all open obligations before enabling that mode. Never run two renewal engines against one subscription. No provider-managed subscriptions are created here.
