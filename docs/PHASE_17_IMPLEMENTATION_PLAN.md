# Phase 17 implementation plan

## Assessment before code changes

The repository has one Spring Boot 3.5 / Java 21 JDBC application and one Angular 21 Mantis application. No AGENTS.md was present. README, CI, requirements and phase guides describe a modular monolith. Compose runs PostgreSQL 17 and Mailpit only. The original release excluded billing, Phase 14 commissions are unrelated to merchant collections and Phase 15 verifies an owner before provisioning one subscription per workspace. Onboarding captures an IANA zone. Session membership and billingAccess protect administrator recovery from entitlement restrictions. PlatformSecurity separately checks the operator and MFA freshness.

V27 already pins plan versions, two-decimal prices, annual terms, tax, unused-service proration, trials, scheduled changes, cancellation, grace, billing holds, usage and entitlement evaluation. SubscriptionService and BillingJob serialize transitions with the subscription row. Keep one open invoice and its generated balance, billing_payment allocation, immutable payment_event, billing_adjustment, subscription_history, platform_event, PDFBox and the unique notification outbox consumed by NotificationWorker. The default catalogue has USD only. Publish ZAR offers through PlanCatalog without assuming a conversion rate or changing an existing contract.

PaymentProvider currently models reviewed transfers and a profile-gated simulation. PaymentService.event takes caller-supplied outcomes for those adapters. Keep remote outcomes unreachable from this API. Phase 7 webhook_item requires integration assets and retains channel payloads. Payment events need independent raw-body authentication and minimal durable identifiers. Reuse the claim and retry pattern without retaining card payloads. Extend the existing Billing and Platform Billing components and role guards. There is no existing OpenAPI file or LOCAL_DEVELOPMENT guide.

## Sequence and invariants

1. Add V28 for remote metadata, consent, attempt claims, receipts, inbox, refunds and comparisons. Bind each gateway database to one environment. Preserve local fixtures and historical invoices. Separate setup funds from subscription revenue.
2. Inject a gateway registry, isolate Paystack contracts, configure fail-closed mode, allowed destinations, timeouts, versioned encryption and signature rotation. Use the existing JDK HTTP client convention. Only retry reads.
3. Commit an invoice claim before dispatch. Exclude pending manual reviews, adjustments and concurrent automatic charges. Never redispatch ambiguous attempts. Confirm reference, domain, customer, amount, currency and ownership independently before sharing Phase 16 settlement. Replay events under the same lock.
4. Extend boundary calculation for calendar anchors and grace. Collect only eligible due invoices with explicit consent. Block stale consent after withdrawal, avoid overriding holds and escalate conflicting late payments. Use reviewable adjustments for refunds and disputes.
5. Expose tenant and MFA-scoped controls, cash reporting, reconciliation and exports. Extend Mantis, test on disposable PostgreSQL with a loopback HTTP provider, fixed clocks, Angular HTTP tests, lint and release builds. Document evidence and outstanding merchant checks.

## Risks and dependencies

A network loss can leave an accepted charge or refund without a local response. Reserve its amount until independent verification. A delayed signed event can race callback or renewal. Reference uniqueness, immutable evidence and guarded terminal transitions matter more than event order. Correct month-end drift, prevent scheduled upgrades from being billed without approval, and keep administrative suspension independent. Keep test and live data, keys and merchant endpoints isolated. Require explicit configuration and review of retry rules, ZAR pricing, PCI scope, token retention, backups and external delivery. No live operations or real refunds during development.

Contract references reviewed before integration include [transactions](https://paystack.com/docs/api/transaction/), [recurring charges](https://paystack.com/docs/payments/recurring-charges/), [verification](https://paystack.com/docs/payments/verify-payments/), [webhooks](https://paystack.com/docs/payments/webhooks/) and [refunds](https://paystack.com/docs/api/refund/).
