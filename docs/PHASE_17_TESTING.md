# Phase 17 verification guide

## Automated checks

Use a clean shell with no merchant or external database variables. Docker should be running. The backend uses PostgreSQL 17.7 Testcontainers, a loopback JDK HTTP fixture, a mutable UTC test Clock and MockMvc. No card data, real merchant credentials or financial transactions are necessary. The tests set an isolated test profile and configure their own host. Do not set production secrets in the test environment.

```powershell
Set-Location C:\codes\LeadsRelay\backend
.\mvnw.cmd "-Dtest=PaymentGatewayTests,PaymentPolicyTests,BusinessJourneyTests,MigrationCompatibilityTests" test
.\mvnw.cmd clean verify
Set-Location ..\frontend
npm run lint
npm test
npm run build
```

Use `-o` only when the Maven cache is populated. The regular suite uses a local Docker engine for each disposable test database. PaymentGatewayTests creates fictional workspaces and sets negotiated amounts through the existing service, without altering an external catalogue. Its local HTTP fixture implements only the Paystack paths exercised in this suite. Browser tests use Angular HttpTestingController. Direct invocation of billing and collection workers in tests keeps timing deterministic. There is no public simulation or clock-shift endpoint.

## Acceptance coverage and remaining checks

| Scenario | Local evidence | External or connected check |
| --- | --- | --- |
| 1. Monthly activation | BusinessJourneyTests registration and trial, PaymentGatewayTests hosted payment, entitlement and receipt assertions | Complete the linked journey with a ZAR test offer |
| 2. Monthly renewal | Concurrent workers, one charge, January through February to March | Verify bank behavior for a reusable test authorization |
| 3. Failed collection | Insufficient funds and deadline tests | Confirm merchant-specific decline vocabulary |
| 4. Recovery | Successful retry, grace restriction, later manual recovery under an independent hold | Confirm mail and UI refresh on a connected site |
| 5. Expired card | Expired method excluded, new default via setup and reclaimed webhook | Check R1 disclosure, issuer authentication and refund workflow |
| 6. Upgrade | Phase 16 quote and settlement, Phase 17 decline preserves previous plan | Complete a prorated hosted upgrade |
| 7. Cancellation | Automatic consent withdrawn, paid term retained, free fallback and late success review | Verify customer-facing date in the workspace zone |
| 8. Refund | Concurrent partial reservations, approved adjustment, full refund and protected export | Compare provider dashboard and statement using authorized test data |
| 9. Missing webhook | Provider list, open reservation, missing webhook finding and allocation | Verify public tunnel and dashboard redelivery |
| 10. Timeout | Server takes order then disconnects or delays response, one dispatch, later verification | Repeat with monitored deployment restarts |
| 11. Tenant isolation | Foreign payment, method and consent requests rejected, unauthorized refund denied | Repeat with two signed-in tenants |
| 12. Annual renewal | Trial conversion and annual renewal. Leap day, local time and calendar unit tests | Verify annual ZAR configuration and notices |
| 13. Trial without consent | Phase 16 expiry and fallback, missing reusable token prevents collection | Schedule a paid plan and let trial end without adding a card |
| 14. Replay | Both orderings, duplicate and replayed events, one receipt and one allocation | Confirm authentic merchant event headers |

Test coverage is split across service, HTTP, database and browser component tests. It does not certify an external merchant journey. The restart test uses an expired persistent lease. Real process termination, high-volume concurrent instances and provider settlement require separate staging exercises.

## Webhook and collection exercises

1. For local signature and delivery checks run `.\mvnw.cmd "-Dtest=PaymentGatewayTests#webhookBeforeBrowserAndReplay" test`. The fixture signs original bytes. Altered content, an expired timestamp and an invalid signature must fail. The legacy test verifies the API-secret signature and downgrade prevention.
2. To test scheduled work run `.\mvnw.cmd "-Dtest=PaymentGatewayTests#checkoutAndSchedulerRaces+failureGraceRetryAndRecoveryPreserveHold+annualTrialConversionAndCancellationRespectConsent" test`. The clock advances without sleeps for billing dates. The transport timeout scenario uses a deliberately slow local response.
3. For a merchant-dependent check follow [TEST setup](PHASE_17_PAYSTACK_SETUP.md). Use only the provider's [South Africa test details](https://paystack.com/docs/v2/za/developer-tools/integration/test-payments). Close a browser after checkout, review the inbox, then open Payments. Expect one payment, receipt, allocation and activation. Compare the masked card, fee and settlement time. Repeat a signed event via the dashboard. Confirm only verification repeats.
4. On an isolated test site, create a test renewal and temporarily interrupt delivery. Run reconciliation, inspect the discrepancy and reverify. Confirm a second Run reconciliation issues no new charge. Test a failed renewal, customer-initiated recovery, expired card replacement, cancellation and manual refund approval. Check logs and CSV for credentials. Never run these exercises against a live account.

See [progress](PHASE_17_PROGRESS.md) for executed checks and [release gates](PHASE_17_GO_LIVE_CHECKLIST.md) for outstanding requirements.
