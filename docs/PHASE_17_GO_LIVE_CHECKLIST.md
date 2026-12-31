# Payment release gates

This checklist requires recorded evidence from the deployment owner. Passing automated tests alone does not authorize live financial operations.

## Merchant and policy approval

- [ ] Confirm the correct South African legal entity, bank details, settlement currency, allowed payment channels, recurring authorizations, fees, refunds and dispute support with Paystack.
- [ ] Approve immutable ZAR plans, annual discounts, VAT treatment, issuer details, support contacts, invoice numbering, terms and consent version.
- [ ] Approve R1 setup collection and manual return procedures, renewal reminders, authorization withdrawal, grace, suspension, refund decisions, data retention and complaint escalation.
- [ ] Confirm issuer and network retry constraints for the merchant. Configure lower retry limits where needed or leave automatic retries disabled.
- [ ] Complete PCI scope, hosted redirect security and privacy review with the acquiring bank or qualified assessor. Establish incident response and key custodians.

## Infrastructure and TEST sign-off

- [ ] Back up PostgreSQL and verify a restored copy. Stop old writers and workers. Apply Flyway through V28. Check subscription counts, immutable invoice snapshots, pending manual transfers, grants and entitlement access.
- [ ] Use independent databases, backups and key stores. Never promote a database containing TEST, sandbox or demo results. Test restore of encrypted authorizations and key rotation.
- [ ] Enforce HTTPS, one exact allowed origin and callback, secure session cookies, signed raw-body webhook delivery, synchronized clocks and ingress throttling. Keep redirects and secrets out of logs.
- [ ] Exercise all [acceptance scenarios](PHASE_17_TESTING.md) against the TEST merchant. Include signed redelivery, interrupted charge and refund responses, statement comparisons, processor fees and failed-event review.
- [ ] Demonstrate restart recovery and multiple application instances at representative load. Review backlog age, database indexes, connection pool, external HTTP limits, worker throughput, near-midnight renewals and reconciliation cursor lag.
- [ ] Confirm in-app notices and authenticated SMTP delivery. Verify billing recovery access without lifting unrelated administrative restrictions. Exercise operator MFA expiry and permission-controlled export.
- [ ] Establish alerts for failures, pending age, unmatched funds, webhook queue age, ledger divergence and expiring credentials. Assign daily reconciliation and escalation owners.

## Controlled production activation

- [ ] Deploy an independent production database and a prod or production profile. Turn off local seeders, sandbox, bootstrap, debug transport logging and test integrations. Keep PAYMENTS_ENABLED=false and PAYMENT_COLLECTIONS_ENABLED=false initially.
- [ ] Store production keys privately. Configure PAYMENTS_MODE=LIVE, PAYMENTS_LIVE_ENABLED=true, PAYMENTS_DEFAULT_PROVIDER=PAYSTACK, PAYSTACK_ENABLED=true, the live sk_live_ key and corresponding whsec_ signing secret. Use matching pk_live_ only if configured. Check the pinned API host and production /billing callback. Register the HTTPS webhook in the correct mode.
- [ ] After written authorization, enable PAYMENTS_ENABLED with automatic collections still off. Observe an authorized hosted transaction and compare merchant records, verified identity, fees, receipt, entitlement and notification evidence. Record the sign-off separately.
- [ ] Check enrolled authorizations and pending obligations before enabling PAYMENT_COLLECTIONS_ENABLED on all instances. Monitor the first authorized renewal, failed collection and settlement reconciliation. Retain a rollback owner and escalation contacts.

## Stop and recover

Disable automatic dispatch first. Keep authenticated events and verification functioning if safe. Stop new enrollment at ingress when needed. Preserve pending references, refund reservations and provider evidence. Never reset attempt states to replay a POST. Restrict affected credentials, rotate them securely and reconcile changes since the last backup before resuming. An older binary lacks V28 reservation checks. Do not run it against an active V28 ledger. Any restore needs a coordinated application and database recovery with external reconciliation.
