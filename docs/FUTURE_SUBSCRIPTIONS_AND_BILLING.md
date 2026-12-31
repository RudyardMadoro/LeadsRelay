# Original Phase 15 commercial extension point

This historical design is superseded by the [Phase 16 implementation](PHASE_16_SUBSCRIPTIONS_BILLING_ENTITLEMENTS.md) and [current architecture](BILLING_ARCHITECTURE.md).

Phase 15 has no plan, trial or commercial limits. A business is identified by workspace.id. Keep a future billing account independent of this ID so branches can share billing without sharing lead history, assignments or grants.

## Authorization order

1. Resolve the session or worker identity, check account and membership status and required grants through IamService.
2. Apply the business lifecycle. Suspended or deactivated workspaces always remain unavailable. Registration, platform administration and required administrative notifications have their own explicitly scoped paths.
3. Register a WorkspaceEntitlements implementation for the workspace and requested capability. IamService invokes it after operational checks for requests and membership-based workers. Extend autonomous workers with the same service when introducing a commercial rule. Use the same decision for request handlers and retry workers. Existing access is unrestricted commercially until an entitlement provider is introduced. Authentication or tenant checks can never be granted by this provider.

Model versioned pricing and entitlement definitions separately from effective-dated subscriptions. Trials, monthly and annual periods, plan changes, cancellation and grace periods belong to subscription state. Evaluate seats, leads and active connections with atomic reservations when a limit actually exists. Meter usage using deduplicated source events. Preserve invoiced amounts, currency, adjustments and payment outcomes as separate financial history. Do not compute tax or historical prices from current plan definitions.

Use verified, idempotent payment-provider callbacks and a transactional outbox for future invoice and collection work. A successful payment may remove a commercial hold only. It cannot approve onboarding, restore a platform suspension, reinstate an account or grant a membership. Audit all overrides and require explicit review for financial adjustments. Introduce these tables and enforcement only alongside real commercial requirements.
