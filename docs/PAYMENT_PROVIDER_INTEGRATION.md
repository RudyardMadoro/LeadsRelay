# Subscription payment integration

LeadsRelay charges its own subscribers. This ledger has no connection to CRM sale values, sales representative commissions or payments a subscriber receives from a customer.

## Invoice and collection

Each issued invoice has one recurring-service line. The database freezes issuer, customer profile, description, contracted price, discount, currency, tax and proposed service dates. Paid amount, credits and status are separate. The generated balance equals total less credits and approved payments. The PDF is produced from the snapshot with the current settlement ledger, approved references and adjustments. An account must be authorized before reading the invoice or any proof. Downloads use attachment disposition and no-store. A changing profile or catalogue cannot rewrite issued terms.

The model reserves DRAFT for future use. The service issues OPEN invoices directly. Partial approval produces PARTIALLY_PAID. Renewal debt starts OVERDUE. Full reconciliation produces PAID. Only eligible unpaid change invoices can be voided or marked uncollectible. Use CREDIT for a reduction of outstanding balance. A fully waived contract should be issued as complimentary access. REFUND and REVERSAL record already reconciled corrections against an approved payment. The original payment remains in gross collections. Cumulative corrections cannot exceed it. This does not move funds, reopen an invoice or silently change service. Operators must separately review access. Adjustment IDs are client-generated UUIDs reused on retries.

## Manual payments

Configure methods and instructions in platform billing settings. An administrator selects an invoice, submits the actual payment date, method, reference and amount in the invoice currency, and may attach a PDF, JPEG or PNG up to 4 MiB. The service checks size, declared MIME and file signature, and keeps bytes in a private PostgreSQL column. File names are generated. File signature checks do not detect malware. Protect backups, scan evidence in a controlled environment and establish a retention policy before accepting customer files. Never request card data, security codes or banking secrets.

Submission creates PENDING only. In **Payments**, select the transaction, compare the bank or cash record with the evidence, reference, currency, account and remaining balance, then enter a reason and confirm APPROVED or REJECTED. Approval rechecks the account and open balance under lock. Partial approval alone cannot activate service. Rejection leaves the invoice payable. Submit a corrected payment with a new reference. References must be unique per provider and workspace. Reused matching submissions return their original record.

## Local sandbox

Enable only in an isolated development instance. The provider bean requires the local profile, excludes prod and production, and requires APP_BILLING_SANDBOX=true. The checkout accepts an invoice UUID and stable reference. The server determines the balance, currency and date. An administrator may simulate PENDING, APPROVED, CANCELLED or FAILED and complete a delayed payment from the Payments tab. Confirmations require the same workspace and a sandbox payment. A browser redirect cannot authorize a real or manual payment.

The service locks the contract, resolves the tenant-scoped payment, checks the adapter's supported outcomes and inserts the provider event key scoped to the payment. Terminal states cannot regress. Reusing an event key has no second effect. An unknown outcome should stay pending while reconciliation is performed. A settlement that exceeds the balance fails, and the transaction rolls back. Review the stored status before retrying an uncertain response. The existing webhook signing secrets are unrelated to billing.

## Hosted card gateway

PaymentProvider retains manual and sandbox outcomes. PaymentGateway isolates remote verification. Paystack is the first implementation. See [architecture](PHASE_17_PAYMENT_GATEWAYS.md), [setup](PHASE_17_PAYSTACK_SETUP.md) and [refunds](PHASE_17_RECONCILIATION.md). Use the provider dashboard in platform billing for remote refunds. Manual adjustments cannot bypass that flow.

For a selected gateway, add a dedicated adapter with externally managed credentials and sandbox account identifiers. Persist checkout/session identifiers, merchant scope and correlation keys. Use an outbox for remote creation and refunds, deterministic provider idempotency keys and a status lookup for ambiguous outcomes. Add a dedicated callback path only after implementing the gateway's verified raw-body signature and timestamp checks, replay protection, durable event storage and merchant-to-account mapping. Resolve tenant and payment through stored server references. Validate transaction, currency, amount and final status against the open invoice before invoking reconciliation. Never authorize a payment from a browser return URL or a client-supplied merchant or tenant ID.

Verify provider test vectors, duplicate and reordered delivery, unknown status, partial settlement, reconciliation, refunds, reversals, secret rotation and operational alarms before launch. Enable recurring collection only with a verified mandate and a provider that supports it. No external transactions are needed to run this phase.
