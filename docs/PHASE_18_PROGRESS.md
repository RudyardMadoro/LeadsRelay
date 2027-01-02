# Phase 18 delivery checklist

- [x] 18.1 Review requirements, architecture, UI, existing contracts, security, CI and test tooling.
- [x] 18.2–4 Scoped layout, routing, session handling, navigation and footer.
- [x] 18.5–7 Home, inbox, feature showcase, integrations and industries.
- [x] 18.8–10 Public catalogue, pricing UI and registration intent.
- [x] 18.11–12 Enquiries, acknowledgements, internal sales and retries.
- [x] 18.13–15 Attribution, conversion reporting and operator configuration.
- [x] 18.16–17 SEO, draft policies and consent controls.
- [x] 18.18 Browser review and refinement.
- [x] 18.19 Automated and regression checks.
- [x] 18.20 Runbooks and release checks.

## Verification

- V28 baseline upgraded through V29. The Maven verification run passed 262 tests with no failures, errors or skips.
- Angular lint, production build and all 186 ChromeHeadless tests passed.
- Local Chrome exercised 27 canonical routes, 56 viewport checks, public and authenticated journeys, temporary Mailpit, internal CRM assignment and a local sandbox payment. No real email, provider transactions or deployment.
- The existing three signed-in integration routes retain their guards. Signed-in readers use explicit public aliases. Existing registration, commercial policy, CRM routing and platform MFA remain authoritative.

Read the [delivery report](PHASE_18_DELIVERY_REPORT.md) and [remaining release gates](PHASE_18_GO_LIVE_CHECKLIST.md). Hosted Paystack testing, live host checks, independent accessibility assessment and content approval are outstanding.
