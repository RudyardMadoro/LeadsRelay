# Payment security and audit boundary

## Roles and environments

Workspace billing requires an authenticated active WORKSPACE_ADMIN membership in that workspace, or its verified onboarding owner under the existing billingAccess checks. A commercial suspension preserves recovery access. Workspace lifecycle suspension and identity restrictions still apply. Platform grants do not imply tenant access. Platform reporting requires PLATFORM_SUPER_ADMIN and a recent MFA challenge. Refunds, reconciliation actions, webhook replay and exports require a challenge within five minutes. Browser origin checks apply. Existing database request buckets limit sensitive actions by actor to 60 in 15 minutes. Rate limit the public webhook by traffic volume at the trusted ingress without interfering with legitimate redelivery.

A gateway requires explicit enablement. TEST requires a local or test profile without prod or production. LIVE requires PAYMENTS_LIVE_ENABLED=true and rejects local and test profiles. Use a dedicated database, credential store, signing secrets and encryption keys per environment. A singleton database record pins the mode on first activation. Do not change or remove it to promote TEST. Production profiles reject test merchant data and existing simulator payments. The Phase 16 simulator has a separate local-only profile guard and cannot be enabled with a gateway. Only automated tests use a loopback mock. The live API destination is pinned and checkout is restricted to the provider's HTTPS host. Browser-supplied amounts and status fields cannot authorize settlement.

## Credentials and rotation

Keep API secrets and webhook keys in a server-side secret manager. Use independent random material for PAYMENT_ENCRYPTION_KEY, MFA and CRM credentials. Generate at least 32 random bytes and store a text encoding with a stable alphanumeric PAYMENT_KEY_ID. AES-GCM uses a fresh IV and additional authenticated data binding workspace, provider, mode, authorization email and card signature. The vault holds a reusable authorization only after a verified eligible card payment with explicit terms. Card removal erases ciphertext. No PAN, CVV, PIN or raw provider payload is retained. Never log HTTP bodies, SQL bind values, redirect capabilities, keys or authorization responses. Treat support notes, exports, database backups and traces as sensitive.

1. Disable collections on every instance, drain active operations and retain a protected database backup. Preserve the previous key in secure storage.
2. Supply the previous pair in PAYMENT_PREVIOUS_KEY_ID and PAYMENT_PREVIOUS_ENCRYPTION_KEY. Deploy a distinct current ID and new secret together to all workers.
3. Existing cards decrypt with the matching key. The next eligible automatic claim re-encrypts the code with the current key. Monitor counts by key ID only. Obtain a fresh hosted authorization for dormant cards or remove them with the owner's approval.
4. Retire the previous key from running instances only when no active rows need it. Keep offline recovery material for retained encrypted backups. Only one previous key is supported at once.

```sql
select split_part(encrypted_code,':',1) as key_id,count(*)
from payment_method where removed_at is null group by 1;
```

## Webhook trust

```mermaid
sequenceDiagram
    participant Paystack
    participant Ingress
    participant DB
    participant Worker
    Paystack->>Ingress: Original signed bytes
    Ingress->>Ingress: Check signature and applicable timestamp
    Ingress->>DB: Insert digest and minimal routing data on conflict do nothing
    DB-->>Ingress: Durable commit
    Ingress-->>Paystack: HTTP 200
    Worker->>DB: Lease next available event
    Worker->>Paystack: Retrieve transaction or refund
    Worker->>DB: Apply verified result or record review
```

[Paystack's webhook guidance](https://paystack.com/docs/payments/webhooks/) describes a timestamped Paystack-Signature header. The adapter verifies HMAC-SHA512 over timestamp, period separator and original bytes using the complete signing secret. It rejects timestamps beyond 300 seconds, checks v1 entries with constant-time comparison and supports PAYSTACK_PREVIOUS_WEBHOOK_SECRET during rotation. When configured, the signing secret is mandatory. Older accounts without an active signing secret can authenticate x-paystack-signature using the API secret over the original bytes. The legacy scheme has no timestamp. Keep deduplication and terminal event history. Coordinate activation of new keys and test both valid and invalid deliveries.

The endpoint caps bodies at 256 KiB. A SHA-256 digest scoped to provider and mode deduplicates exact repeats. Semantically repeated payloads still converge under the subscription lock. Charge events only request server verification. Disputes create review records. Refund events trigger status lookup. Transaction reversals are detected during verification and routed to review. Unknown event types have no financial effect. No external webhook selects a trusted workspace.

## PCI review

The browser leaves LeadsRelay for hosted entry. Redirect integrity, application access controls, dependency hygiene, secure administration, key custody, monitoring and incident response remain important. Review [PCI SSC guidance on redirecting websites](https://www.pcisecuritystandards.org/faqs/1439/) and the [SAQ A eligibility clarification](https://blog.pcisecuritystandards.org/faq-clarifies-new-saq-a-eligibility-criteria-for-e-commerce-merchants). Obtain current merchant scope and validation requirements from the acquiring bank or qualified assessor. This implementation makes no PCI DSS compliance claim.
