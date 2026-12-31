# Subscription collection operations

## Schedule and commitment

LeadsRelay owns scheduling. [Paystack's South African recurring guide](https://paystack.com/docs/v2/za/payments/recurring) describes charging reusable authorizations separately from provider-managed subscriptions. Do not create Paystack plans, subscriptions or another charge scheduler for these contracts.

```mermaid
flowchart TD
  A[BillingJob locks the due contract] --> B{Cancel or free?}
  B -->|Yes| C[End paid term or continue free]
  B -->|No| D[Issue one immutable renewal invoice]
  D --> E{Eligible and explicitly enrolled?}
  E -->|No| F[Offer manual payment or hosted checkout]
  E -->|Yes| G[Lock, check balance and commit attempt]
  G --> H[Send one authorization charge outside the lock]
  H --> I[Verify reference]
  I -->|Confirmed| J[Allocate, advance term, issue receipt and stop retries]
  I -->|Unknown| K[Reserve invoice and poll without charging]
  K --> I
  I -->|Final decline| L{Retry eligible?}
  L -->|Yes| M[Wait until retry day]
  M --> E
  L -->|No| F
```

BillingJob continues to own period changes and invoice generation. PaymentJobs.run is the only automatic dispatch path. It checks open, overdue and partly paid invoices with an explicit automatic flag. A worker locks the subscription using SKIP LOCKED, checks workspace lifecycle, billing hold, current consent version, provider, environment, valid default authorization, invoice balance, due date, cancellation and prior attempts again, then commits one reservation. A pending transfer also blocks dispatch. The dispatch commitment is the cutoff for consent withdrawal. Disabling renewal cannot recall a request already committed. Withdrawal cancels future retries and changes the revision so that an older checkout cannot re-enroll the business.

HTTP operations occur after commit. An unconfirmed attempt becomes eligible for verification after two minutes, then normally every five minutes. Recovery workers use conditional deadlines. A crash between reserving and sending can leave no provider transaction. Investigate that reference with the provider. Never release or repeat a reservation solely due to age or an HTTP error. See the [review procedure](PHASE_17_RECONCILIATION.md).

## Calendar and changes

Paid terms snapshot the workspace IANA zone and day of month. Times persist as UTC instants. The next local monthly or annual boundary clamps the day in a short month and returns to the anchor later. A January 31 start reaches February 28 or 29, then March 31. A leap-day annual start returns to February 29 in a leap year. Existing contracts without an anchor derive it from their recorded period start. Historical days lost to earlier clamping cannot be reconstructed. Timezone edits do not reprice or move an active paid term. Usage continues to use UTC months.

Payment during a renewal period retains the invoiced start. If a whole proposed period has passed, Phase 16 starts a fresh term at recovery. A paid upgrade uses the Phase 16 unused-time discount and tax, and grants new features only after settlement. A failed change preserves the previous paid term. A scheduled downgrade takes effect at the boundary. An existing partially paid change or an unresolved gateway payment blocks automatic replacement. Review those invoices before proceeding.

A business can select a paid plan for trial end and register a card separately. The boundary produces an invoice. Eligible consent and a reusable card allow collection. Without them, the business can pay the invoice from Billing. Trials without a selected plan follow the existing fallback or expiry setting. Disabling automatic payment leaves manual renewal available. Cancel renewal schedules the Phase 16 end-of-term fallback and stops future collection. The existing policy requires resolving an open invoice first. An authenticated late success on a terminal failure or cancelled obligation raises UNALLOCATED. It never restarts a cancelled plan. Investigate and return or allocate funds through a reviewed correction.

## Recovery policy

| Day from due date | Default behavior with the gateway enabled |
| --- | --- |
| 0 | Issue renewal, PAST_DUE and payment notice, preserve grace. Successful settlement immediately clears debt |
| 1 | First eligible retry |
| 3 | Second eligible retry and overdue reminder |
| 7 | Final eligible retry and grace warning |
| 8 | Entitlement checks restrict paid activity, billing remains available |
| 14 | SUSPENDED and no more automatic collections |

PAYMENT_GRACE_PERIOD_DAYS defaults to -1 to inherit the platform graceDays setting. An enabled gateway includes day zero, so seven additional days end at day eight. PAYMENT_SUSPEND_DAY controls suspension. Configure the restriction deadline before suspension. Without the gateway the original Phase 16 deadline applies. Billing policy reminders handle trials and approaching renewals. PAYMENT_CARD_REMINDER_DAYS controls expiry warnings. Existing issued deadlines remain pinned.

PAYMENT_RETRY_DAYS takes ascending day offsets. PAYMENT_MAX_RETRIES permits zero through three retries. Only verified failures classified as insufficient funds or explicitly temporary can be scheduled. The worker allows at least 24 hours after a failure. A late attempt can push a retry back. Expired cards, invalid methods, additional authentication, other declines and cancelled attempts require human action. Outages, timeout, transport failures, reversed payments and unresolved mismatches go to verification or review. Confirm merchant and card-network limits before enabling retries. Set retries to zero when the policy is uncertain. Never add another retry mechanism outside the application.

A payment cannot clear an administrative hold, identity suspension or workspace lifecycle restriction. Service returns through the same Phase 16 entitlement resolver. Business data is preserved.

## Monitoring

PAYMENT_COLLECTION_POLL_MS defaults to 60000. PAYMENT_COLLECTION_BATCH_SIZE limits a pass to 100. Webhooks, reconciliation and collection use separate worker tasks so gateway latency does not block CRM jobs. Check Micrometer timers leadsrelay.payment.provider by operation and result, leadsrelay.payment.outcomes by status, and leadsrelay.failures by operation. Use the platform attempts and reconciliation views for retry counts, unknown results and outstanding work. Restrict metric export to approved internal collectors. Keep credentials, payloads and customer details out of metric labels.

```sql
select state, count(*), min(attempted_at) oldest from payment_attempt
 where state in ('PROCESSING','UNKNOWN','PENDING','INITIALIZED') group by state;
select status, count(*), min(received) oldest from payment_webhook
 where status <> 'PROCESSED' group by status;
select status, sum(amount), min(requested) oldest from payment_refund
 where status in ('PROCESSING','REQUESTED') group by status;
```
