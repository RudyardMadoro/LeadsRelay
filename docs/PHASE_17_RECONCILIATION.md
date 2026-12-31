# Reconciliation, refunds and recovery

Open Platform administration → Subscriptions & billing → Payments and collections with a recently challenged platform operator account. Choose a business, plan, reference, invoice, date range, status, environment, currency or provider. Date filters use inclusive UTC dates. Tables show 25 rows per page. CSV export uses the Phase 14 spreadsheet formula guard and refuses more than 10,000 rows. Narrow the date range before exporting large sets.

Cash metrics start with approved invoice payments. A successful retry contributes once. Today and month totals use UTC settlement dates within the selected range. Success percentage uses confirmed approved and failed payments. Recovery counts approvals after an earlier failed payment on the same invoice. Net subtracts confirmed refunds and known processing fees from gross. Refunds use completion date and are independent of the transaction status filter. Setup payments are visible separately in transactions. Portfolio counters show current accounts across businesses for the configured merchant, with outstanding balances and upcoming renewals in the selected currency. Discrepancies include unmatched references that have no known currency. Use Analytics for Phase 16 contracted MRR and ARR. Never convert currencies implicitly.

## Work queue

Scheduled comparison defaults to every 15 minutes via PAYMENT_RECONCILIATION_MS. The first scan starts PAYMENT_RECONCILIATION_DAYS days back, initially seven. A durable cursor reads transaction and refund listings over fixed bounds, one page per pass. Later windows overlap by an hour. Use Run reconciliation to advance additional pages. A lease protects the cursor for ten minutes after interruption. Approved internal payments are also rechecked in bounded batches when their last check is older than a day. Monitor cursor lag. Reconciliation can verify and allocate an existing payment. It cannot create checkout, authorization charges or refunds.

| Finding | Action |
| --- | --- |
| MISSING_WEBHOOK | Inspect delivery and signatures, reverify the stored transaction and replay an authenticated event if necessary |
| MISSING_INTERNAL, UNALLOCATED, DUPLICATE | Compare merchant reference, transaction ID, workspace, customer and invoice history. Quarantine any extra funds for an authorized correction |
| MISSING_PROVIDER, STUCK_PENDING, TIMEOUT, NETWORK, OUTAGE | Check provider status by the same reference. Keep the reservation, restore connectivity and reverify |
| AMOUNT_MISMATCH, CURRENCY_MISMATCH, ENVIRONMENT_MISMATCH, CUSTOMER_MISMATCH, ID_MISMATCH | Stop affected collections, validate the merchant configuration and investigate. Never edit historical invoice terms to force a match |
| DISPUTE events, REVERSED | Review evidence and deadlines in the merchant dashboard. Preserve the original allocation. Determine any access change separately |
| REFUND_DISCREPANCY, UNMATCHED_REFUND or refund lookup failure | Compare refund ID, request reference, original provider transaction, domain, amount and currency before further action |

For each case inspect the transaction, attempts, receipts, webhook queue and audit records. Reverify first. Failed webhooks retry with backoff up to PAYMENT_WEBHOOK_MAX_ATTEMPTS, initially five, and can be replayed manually. A worker crash allows a new claim after three minutes. Enter a specific resolution reason referencing the external evidence. Resolution records the operator and time. It does not release an uncertain charge, initiate money movement or change the contract. A future recurrence can open a new case. When the provider cannot confirm an attempted transaction, keep it reserved and escalate to merchant support. There is no force-success or force-release endpoint.

## Refunds

1. In Transactions, identify the approved payment and inspect earlier or pending refunds, disputes and remaining amount. Confirm the business, mode, currency, returned amount and reason. Use Refund with fresh MFA. A setup payment is identified by SETUP and has no invoice.
2. The service locks the subscription and reserves the amount. Concurrent requests cannot exceed the original less completed and pending amounts. The UUID request key is also the remote refund reference. Reuse it only for identical parameters. An ambiguous POST remains reserved. Do not repeat the request with another key.
3. Check Refunds and the [provider refund contract](https://paystack.com/docs/api/refund/). The transaction must be within the last year. The initiation response does not establish success. Provider ID lookup or a reference search after interruption verifies the original transaction, currency, amount and mode. Pending and processing retain the reservation. A confirmed processed refund records a separate adjustment for invoiced funds. A confirmed failure releases the reservation. Needs-attention requires provider review. CANCELLED is reserved for supported providers. No Paystack cancellation endpoint is assumed.
4. Confirm the receipt and original gross allocation remain unchanged, the refunded total is correct, customer notice was queued and the financial report reflects the adjustment. Both partial and full refunds preserve existing access. A full return merits a separate contract and renewal decision. Use existing cancellation or hold policy if justified. Never override a security restriction to issue a refund.

For an outage disable automatic dispatch with PAYMENT_COLLECTIONS_ENABLED=false on every node while leaving verification and signed intake available. Preserve keys, queue rows and reservation IDs. After recovery compare outstanding attempts, settle deterministic matches, review exceptions and enable collections only after backlog inspection.
