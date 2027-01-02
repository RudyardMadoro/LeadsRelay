# Phase 18 · Local testing

## Repeat the checks

Use JDK 21 on PATH, Node 22.12 or 24, npm, Docker with Linux containers and a local Chrome installation. See [local development](../LOCAL_DEVELOPMENT.md). Use synthetic records, an isolated database and Mailpit. Keep live payments, recurring collections, production SMTP, provider credentials and real channel dispatch disabled.

From the repository root in PowerShell, run the following with Docker available. Install frontend dependencies with `npm ci` on a clean checkout.

```powershell
Set-Location backend
.\mvnw.cmd -B verify
Set-Location ../frontend
npm run lint
npm test
npm run build
Set-Location ..
node frontend/e2e/phase18.cjs
```

The [browser runner](../frontend/e2e/phase18.cjs) requires the Playwright Node package resolvable from the project or NODE_PATH. If it is unavailable, install it in a separate tools directory with `npm install --prefix .tools/browser playwright` and set `$env:NODE_PATH=(Resolve-Path .tools/browser/node_modules).Path` for that terminal. No additional frontend runtime dependency is needed. Cache the Docker images `postgres:17.7-alpine` and `axllent/mailpit:v1.27` before running. The runner uses --pull=never and the verified backend JAR.

The script binds temporary services to loopback on random ports, creates synthetic credentials in memory, points email to Mailpit and starts the Spring local profile. It provisions an isolated routing fixture, then restarts with that approved sales workspace. Browser requests use the built frontend files and local Spring APIs. The existing local billing simulator is enabled only in that child process. External checkout, recurring collection and real outbound channel delivery are off. The runner closes Chrome and stops its own disposable containers in a finally block. Inspect ignored evidence in `.tools/phase18/`. Never distribute captures from a live workspace.

## Regression and browser coverage

- Maven runs the existing IAM, onboarding, CRM, channel, routing, work, reporting, billing, payment, mail and migration tests. [BusinessJourneyTests](../backend/src/test/java/com/leadsrelay/iam/BusinessJourneyTests.java) exercises public projection, unsupported intervals and currencies, changed and removed offers, expiry, input constraints, origin, size, throttling, event and request replay, missing routing, recovery, contact matching, owner tasks, tenant boundaries and paid conversion criteria.
- Angular tests include [marketing.spec.ts](../frontend/src/app/features/marketing/marketing.spec.ts). They cover menus, drawer, public and authenticated actions, keyboard tabs, FAQ, comparison data, failure recovery, currency, user choice, form retry and consent. The existing root test expects a public homepage when signed out.
- Chrome checks public pages, metadata, the anonymous registration link, FAQ, desktop and mobile navigation, keyboard showcase, skip link, mobile comparison scrolling, unknown routes, denied inbox access, platform MFA, configuration, Enterprise contact, a demo request, synthetic mail, annual plan selection, verification in a new session, onboarding, Billing and CRM processing. A genuine hosted Paystack transaction is outside this local fixture.
- The width matrix covers home, product, pricing, contact, demo, real estate and WhatsApp at 360, 390, 430, 768, 1024, 1366, 1440 and 1920 CSS pixels. Compare screenshots for typography, alignment, readable previews and navigation. Check the comparison table scrolls locally. Also inspect the drawer, footer, showcase, registration, dashboard, platform and acquisition views.

## Manual release checks

1. Visit a campaign URL with a new browser profile. Reject optional tracking, verify no visit request and confirm form submission and registration still work. In another session allow analytics, change campaign, submit and inspect first and last touches. Withdraw consent and verify further visits stop.
2. Check the platform warning with no approved workspace. Save an active workspace and both services. Review requests, tasks, reasons and retries. A workspace-only user must be refused platform detail and export. A second workspace must see no lead.
3. Change a plan using the existing editor between registration and verification. Inspect the warning in onboarding and require fresh review in Billing. Test the trial/free transition and a supported ZAR price on an isolated setup. Use the [Phase 17 test guide](PHASE_17_PAYSTACK_SETUP.md) only with a separately approved test merchant and test keys.
4. Verify correct banner text for disabled registration and a changed privacy version. Confirm form errors, browser zoom, focus order, Escape, dialog return focus, keyboard table scrolling, reduced motion and screen reader behaviour across supported browsers.
5. Run representative mobile and desktop Lighthouse checks on a production-like HTTPS host. Record configuration, LCP, CLS and actual performance, accessibility and SEO results. Local build size, screenshots and DOM assertions cannot establish those scores.
