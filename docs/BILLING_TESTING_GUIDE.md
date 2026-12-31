# Billing testing guide

## Local startup

Use a disposable local PostgreSQL instance, Mailpit and fictional identities. The existing [Windows instructions](../README.md#windows-powershell-setup) cover JDK 21, Node 22 or 24, Docker Desktop, the Maven wrapper and Angular CLI. Retain existing environment files. Never point a demo at a shared database.

From the repository root, after importing your local environment as in the README, run the following. The values below use the default Compose ports. Verify the database target before starting Spring. The application runs Flyway on startup.

```powershell
docker compose --env-file .env up -d postgres mailpit
$env:SPRING_PROFILES_ACTIVE = 'local'
$env:APP_BILLING_SANDBOX = 'true'
$env:APP_BILLING_DEMO = 'false'
$env:OUTBOUND_DISPATCH_ENABLED = 'false'
$env:ALLOWED_ORIGIN = 'http://localhost:4200'
$env:SMTP_HOST = 'localhost'
$env:SMTP_PORT = '1025'
$env:TERMS_URL = 'http://localhost:4200/local-evaluation.html#terms'
$env:PRIVACY_URL = 'http://localhost:4200/local-evaluation.html#privacy'
$env:TERMS_VERSION = 'local-evaluation-only'
$env:PRIVACY_VERSION = 'local-evaluation-only'
Set-Location backend
.\mvnw.cmd spring-boot:run
```

In another terminal from the repository root, run `Set-Location frontend`, `npm ci` if dependencies are absent, and `npm start`. Open [LeadsRelay](http://localhost:4200), [Mailpit](http://localhost:8025) and [API health](http://localhost:8080/actuator/health). Confirm Flyway V28. Registration requires an enabled platform policy and both document URLs and versions. See [mail setup](EMAIL_CONFIGURATION.md). For Phase 17, use [gateway testing](PHASE_17_TESTING.md) with the billing simulator disabled.

Existing database configuration uses DATABASE_URL or POSTGRES_DB and POSTGRES_PORT, plus POSTGRES_USER and POSTGRES_PASSWORD. BACKEND_PORT defaults to 8080. The Angular proxy expects localhost:8080. The manual provider needs no external credentials. Tax defaults to zero. For production security and key requirements see [rollout](BILLING_ARCHITECTURE.md#deployment).

## Optional development fixtures

Before the Spring startup above, enable APP_BILLING_DEMO=true and supply a new local BILLING_DEMO_PASSWORD of at least 16 characters through a private environment. The runner requires local, the enabled sandbox, and disabled outbound dispatch. It refuses account collisions and uses the application_metadata marker phase16_demo. A repeat leaves existing fixtures unchanged. Disable the demo flag after seeding. Keeping sandbox enabled in local allows simulated collection.

Sign in as `billing-owner@example.test` using that private password. Switch between the twelve businesses prefixed **Billing demo**. The near-limit account starts at 94 leads. The over-limit Starter account has six members. The manual account has a pending bank transfer. There are separate free, starter, professional, enterprise, trial, expiring, overdue, grace and suspended cases. Overdue advances into grace on the next pass. Seed states are synthetic, including the zero-price Enterprise fixture.

For operator review, use the dedicated operator-only mode in [platform setup](PLATFORM_ADMIN_GUIDE.md#local-fixtures) with APP_PLATFORM_DEMO=true and APP_PLATFORM_DEMO_OPERATOR_ONLY=true on first startup. Supply private PLATFORM_DEMO_PASSWORD, PLATFORM_DEMO_TOTP and a stable private PLATFORM_MFA_ENCRYPTION_KEY as specified there. Use a separate browser profile for `operator@example.test`. Open [platform billing](http://localhost:4200/platform/billing) and confirm the MFA challenge. Keep operator provisioning and secrets out of the repository. Remove the one-time seed flags and demo secrets when the initial run is complete.

## Automated checks

Use a local Docker engine. Backend integration tests create isolated PostgreSQL 17.7 containers. They do not reset the development database. These PowerShell commands run from the repository root.

```powershell
Push-Location backend
.\mvnw.cmd "-Dtest=BusinessJourneyTests,MigrationCompatibilityTests" test
.\mvnw.cmd verify
Pop-Location
Push-Location frontend
npm run lint
npm test
npm run build
Pop-Location
```

To exercise time without waiting, run individual BusinessJourneyTests methods with the Maven wrapper, for example `.\mvnw.cmd "-Dtest=BusinessJourneyTests#trialFreeCheckoutIsolationAndRenewal" test`. These tests move only the dedicated container's contract dates or usage month, then drive BillingJob in a transaction. They also run simultaneous passes. Production exposes no date shift endpoint. Billing services use the application Clock. Database write triggers use statement time unless an isolated transaction sets app.billing_now for a test.

## Acceptance walkthrough

| Scenario | Manual check | Automated evidence in BusinessJourneyTests |
| --- | --- | --- |
| 1 | Register, verify via Mailpit, check trial dates during setup and launch twice | startBilling checks one 14-day Professional trial using the existing registration and launch helpers |
| 2 | Use the expiry case to confirm Free fallback and no destructive cleanup | trialFreeCheckoutIsolationAndRenewal, configurationRoundingAndTrialPolicy |
| 3 | Use the near-limit business, create six distinct opportunities, retry a prior request and check usage. At 100 a new lead is blocked. Review inbound items in Overview | concurrentLeadLimitAndBlockedReplay tests two competing creates, a persisted fixture event, warnings, rollover and exactly one recovery |
| 4 | Select Starter on Free, preview, confirm and open Pay now. Simulate PENDING and then APPROVED from Payments. Confirm CSV access | trialFreeCheckoutIsolationAndRenewal includes duplicate and late events |
| 5 | Submit a partial or full transfer with fictional proof. Review in the operator profile. Check the invoice balance, PDF, history and evidence isolation | manualApprovalAndOverride, partialReviewEvidenceCreditsAndReversal, rejectedOrExcessiveManualPaymentLeavesInvoiceOpen |
| 6 | Preview Starter from a paid higher tier with six users. Verify the one-seat excess and preserved users after the boundary | pricingPublicationAndDowngradeImpact |
| 7 | Inspect overdue, grace and suspended fixtures. Pay the suspended account invoice and verify normal access. Repeat with a separate platform hold | trialFreeCheckoutIsolationAndRenewal, scheduledPaidMigrationRequiresSettlementAndPreservesHold |
| 8 | Publish a new price and compare versions and subscribers. Verify the previous contract price and preview the new offer | pricingPublicationAndDowngradeImpact |
| 9 | Open another business's billing URL using an unrelated session. Confirm 404 and no financial response. Check business administrators receive 403 on operator APIs | trialFreeCheckoutIsolationAndRenewal, partialReviewEvidenceCreditsAndReversal |
| 10 | Check monthly and annual MRR, collected cash, recent conversions and plan mix against persisted transactions. Drill into a version's subscribers | trialFreeCheckoutIsolationAndRenewal compares MRR, ARR, collection and outstanding balance before and after the USD 228 annual purchase and a duplicate confirmation |

For failure handling, use FAILED or CANCELLED, verify no activation, and start a fresh attempt with a different reference. For manual rejection, use a reason and check it appears in Payments. For a duplicate manual decision, repeat the same request and check the original terminal state. For a refund, select an approved payment, enter the amount and reason, and confirm the correction. No external movement of funds occurs.

The repeatable automated suites use Spring MockMvc, Testcontainers and separate Angular tests with controlled HTTP. A [connected Chrome walkthrough](PHASE_16_PROGRESS.md#release-checks) covered selected mobile and desktop paths with the compiled app. Before releasing to customers, repeat with the deployment proxy, supported devices and an administrator test mailbox.
