# Billing architecture and rollout

The V27 foundation below is extended by [V28 gateway transactions](PHASE_17_PAYMENT_GATEWAYS.md). See [collections](PHASE_17_RECURRING_COLLECTIONS.md) for the calendar, consent, retries and grace policy, [reconciliation](PHASE_17_RECONCILIATION.md) for operator controls and the [OpenAPI extension](phase-17-openapi.yaml) for routes. Deploy V28 with all previous application writers stopped. Back up merchant data and encryption keys separately. Each merchant database has a single gateway environment.

## Boundary and authority

Phase 15 represents one registered business with one workspace. The workspace UUID is the billing owner. app_user is global and can belong to multiple businesses. Changing the active workspace selects a different membership and commercial contract. It cannot increase capacity on the original business. Registering another business creates an isolated tenant with its own members, assets and CRM records. This release has no shared branch model. Before adding branches introduce a shared billing owner and move the locking and usage boundary to that owner.

Spring JDBC and PostgreSQL remain the transaction boundary. IamService resolves the opaque session, account, active membership and permission, and applies lifecycle and WorkspaceEntitlements. The recovery path uses billingAccess with an explicit WORKSPACE_ADMIN check, including the verified onboarding owner. A platform grant does not confer workspace access. PlatformSecurity checks fresh MFA for operator writes and payment evidence. Existing administrators carry the full relevant billing permission set. There are no separate finance clerk roles.

## V27 schema

| Object | Purpose and invariant |
| --- | --- |
| billing_plan, plan_version, current_offer | Editable draft, immutable numbered terms, currently effective highest version per active code |
| feature_catalogue, billing_terms, entitlement_override | Valid flags and limits with effective-dated replacements |
| subscription, subscription_history | One row per workspace, row lock, revision, immutable transition snapshots, actor, reason and time |
| billing_usage, usage_counter, enforce_capacity | Live capacity and transactionally metered UTC lead buckets |
| billing_settings, billing_profile | Singleton policy with revision and one billing address per tenant |
| invoice, invoice_number | Globally sequenced numbers, single subscription line per invoice, immutable profile and amounts, mutable settlement fields and generated balance |
| billing_payment, payment_event, billing_adjustment | Single invoice allocation per payment, provider deduplication, review, private proof and retained corrections |
| notification, webhook_item | Existing outbox with a unique commercial key, timestamps for blocked intake and retention tombstones |
| platform_event | Existing immutable operator audit, including sensitive plan, evidence and finance actions |

Published terms contain feature keys, numeric limits and explicit currency prices. An archived plan remains addressable from contracts and invoices. Neither changing the public offer nor adjusting the new-customer policy reprices existing subscribers. Scheduling stores a target version, interval and price. The UI uses that pinned offer for impact review. Re-evaluate open changes before withdrawing a plan.

## Transaction boundaries and jobs

SubscriptionService, PaymentService and administrative changes take the account row lock before financial writes. Server-side calculations use decimal amounts and two-decimal HALF_UP rounding. Only supported ISO currencies with two fractional digits can be configured. Prices and recurring revenue exclude tax. A tax percentage applies to the line after unused-service credit. Do not combine currencies. No tax jurisdiction, conversion or tax filing is inferred.

BillingJob starts after 30 seconds and normally runs every minute. Tune app.billing-initial-delay and app.billing-poll-ms in milliseconds. Each account runs in a separate transaction with FOR UPDATE SKIP LOCKED. An overlapping pass skips a busy account. Period boundaries, unique outbox keys, terminal statuses, an open-invoice partial unique index and row locks protect retries. A missed boundary is evaluated again on the next pass. Warnings use current usage, so a transient capacity spike between polls can go unseen. The worker traverses all contracts per pass. Load-test the scan before high-volume rollout.

The worker handles reminders, renewal, expiry, suspension, threshold warnings, retention and eligible replay. Expiring overrides and month boundaries are resolved on read, without destructive reset jobs. NotificationWorker reuses the existing SMTP retry policy. It selects an eligible workspace administrator, preferring the owner. All workspace administrators can see the latest 30 notices. SMTP acceptance followed by a process crash can still duplicate mail. Monitor leadsrelay.failures operations billing, billing_intake_expired and email, the billing job error log, outstanding invoices and oldest blocked items. Investigate exhausted notification attempts. No payloads or evidence belong in logs.

## Metrics

Use the operator Analytics page. The default window starts on the first day of the month eleven months before today and includes today. Use inclusive UTC dates up to five years. Current counters use current persisted state even when a historical range is selected.

- Businesses count workspaces with a contract, including legacy accounts. Unverified drafts are excluded. Paying means ACTIVE, unheld and positive price. Free counts unheld ACTIVE zero-price contracts including complimentary and Legacy. Active trials have TRIALING status. Expiring soon means a trial end within seven days.
- MRR sums eligible monthly contract prices and annual prices divided by 12, with rounding after aggregation. ARR multiplies the unrounded result by 12. ARPA averages eligible monthly values. Platform lifecycle suspension alone does not terminate the contract. Past due, grace, expired, trial, zero-price and billing-held accounts contribute zero. Plan mix counts all current contracts and shows eligible MRR separately.
- Outstanding sums collectible balances. Overdue counts overdue invoices and late partially paid invoices. Collected is gross approved payments by settlement time, including tax. Refunds and reversals appear separately using adjustment time. No cash transaction changes MRR by itself. Currency buckets are independent.
- New paid counts positive-price ACTIVATED and TRIAL_CONVERTED events. Upgrades count UPGRADED events. Downgrades count scheduling events and cancellations count effective cancellation. Conversion divides trials that both started and converted in the selected range by starts in that range. Churn divides starting eligible customers experiencing cancellation, nonpayment suspension or a move to zero-price service during the range by starting eligible customers. A null percentage means no denominator.
- Monthly trends select the last persisted snapshot per owner before each month end or range end. The growth series counts known contracts. Conversion and churn charts count events, and cash uses settlement time. Charts begin with actual history at migration. No preceding revenue is backfilled. The capacity drill-down lists up to 100 metrics at or above 80% of positive allowances, independently of configurable mail thresholds.

## Deployment

1. Back up PostgreSQL and test on a restored copy. Verify Flyway checksums through V26. Compare counts of workspaces, leads, memberships, signed items and connected assets before and after. Pause old API writers and workers during migration.
2. Start the new Spring build. V27 preserves existing workspaces on a private unlimited Legacy offer. It counts surviving leads from the current month. Historical deleted leads cannot be reconstructed. The privileged bootstrap and legacy demo paths also receive Legacy. Keep BOOTSTRAP_SECRET unset in normal deployments. New registrations provision their contract inside verification.
3. Verify the following checks. The second query must return no rows. A legacy subscription may have changed legitimately after rollout.

```sql
select version,success from flyway_schema_history where version='27';
select w.id from workspace w left join subscription s on w.id=s.workspace_id where s.workspace_id is null;
select v.code,count(*) from subscription s join plan_version v on v.id=s.plan_id group by v.code;
select provider,count(*),min(billing_blocked_at) from webhook_item
 where billing_blocked_at is not null and not billing_expired group by provider;
```

4. Review defaults, sender and issuer details, tax and payment instructions. Use real policy documents, TLS, a secure session cookie, exact ALLOWED_ORIGIN, stable credential and MFA keys, and authenticated SMTP. Leave sandbox and demo switches false, without the local profile. Review billing proof storage, access logs, backups, evidence retention and malware scanning before processing real submissions.
5. Deploy the matching SPA and resume workers. Use an explicit operator migration to move a Legacy account. If rollback is necessary, hold writes and reconcile post-backup payments before restoring the coordinated backup and old binaries. Never reset an existing database or rewrite applied migrations.
