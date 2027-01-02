# Phase 18 delivery report

## Scope and implementation

**1. Summary**  
The existing LeadsRelay application now takes a visitor from public product information through enquiry or plan selection, business registration, verification, onboarding and Billing. Platform operators can manage sales intake and review acquisition. All verification used local synthetic data. No production configuration was changed.

**2. Sub-phases**  
The [implementation checklist](PHASE_18_PROGRESS.md) tracks 18.1–18.20. Repository review, layout, guarded routes, navigation, homepage, showcase, industry and channel content, public pricing, onboarding, enquiries, CRM delivery, measurement, administration, configuration, SEO, consent, responsive review, tests and release documentation are implemented. The [deployment checklist](PHASE_18_GO_LIVE_CHECKLIST.md) stays open for the release owner.

**3. Frontend**  
The [marketing feature](../frontend/src/app/features/marketing) contains MarketingLayoutComponent, HomeComponent, PreviewComponent, ChannelIconComponent, ShowcaseComponent, DetailComponent, FaqComponent, PricingComponent and EnquiryComponent, plus metadata, consent and campaign handling. [AcquisitionComponent](../frontend/src/app/features/platform/acquisition.component.ts) belongs to the protected platform UI. Existing wizard and billing screens display plan intent.

**4. Backend**  
PublicPricing projects the current commercial catalogue. MarketingController, MarketingTraffic and MarketingAttribution handle anonymous DTOs, intake controls and optional measurement. MarketingWorker handles CRM processing, retries, tasks and expiry. AcquisitionController handles platform reporting and configuration. Existing registration, onboarding, billing queries, notifications, work and session handling gained narrow extensions.

**5. Migration**  
[V29__marketing_acquisition.sql](../backend/src/main/resources/db/migration/V29__marketing_acquisition.sql) adds three marketing tables, registration intent and attribution, notification linkage, WEBSITE intake, constraints for system-created tasks and workspace-scoped references. Earlier migrations are unchanged. CI checks the V29 filename.

**6. API surface**  
The anonymous prefix `/api/public` exposes GET `pricing` and `website` plus POST `contact-enquiries`, `demo-requests` and `visits`. The platform prefix /api/platform/acquisition exposes GET overview, enquiries, enquiry detail, settings and export, PUT settings and POST enquiries/{id}/retry. See the [HTTP contracts](PHASE_18_API.md) for exact paths, fields, limits and existing route extensions.

**7. Reuse**  
Mantis, Angular, Inter, Tabler, authentication, platform MFA, audit, notification delivery, service eligibility, routing, lead history, tasks, reporting, the existing registration wizard, versioned plans, trial policy, subscription changes and payment verification remain the shared application infrastructure.

**8. Pricing and onboarding**  
Published public terms drive order, currencies, intervals, savings, feature availability and limits. Unpublished, private and Legacy offers stay out. The server validates plan, version, currency and interval. A stored preference can survive sign-in and verification on another device. Billing requires current-price review, confirmation and the existing settlement process. No automatic payment starts. See [pricing behaviour](PHASE_18_PUBLIC_PRICING.md).

**9. Internal sales**  
An explicit server allowlist limits routing to one selected internal workspace. Requests persist before success, even without routing. Worker transactions match active sales records, resolve ambiguity safely, assign through existing rules and schedule owner follow-ups. The local browser test produced two stored enquiries and acknowledgements, one matched lead and two tasks. Appointment requests require staff confirmation.

**10. Analytics**  
Consented browser sessions provide public page views, pricing views, plan clicks and bounded first and last touches. The platform funnel uses registration records, channel state, subscription history and approved settlements. The first qualifying paid activation per workspace counts once. Simulator events are excluded. See [definitions and retention](PHASE_18_CUSTOMER_ACQUISITION.md).

**11. Security and isolation**  
Public methods and routes are allowlisted. Size limits, request quotas, a honeypot, input constraints and request keys protect submissions. The existing browser-origin policy and session checks remain in effect. The platform checks MFA and audits sensitive operations. Read access to acquisition does not confer tenant membership. Aggregate exports omit prospect details.

**12. SEO and deployment**  
The production build generates canonical metadata, social tags, JSON-LD, sitemap, robots and a noindex private fallback. Browser routing retains the existing authenticated integration pages. Public aliases serve signed-in readers for three overlapping paths. [Hosting instructions](PHASE_18_SEO_DEPLOYMENT.md) cover static route shells, API proxying, caching and status codes.

## Local verification

**13. Executed checks**

| Check | Observed result |
| --- | --- |
| Java 21 Maven wrapper, offline verify | 262 passed, zero failed, errored or skipped. Includes 21 BusinessJourneyTests, 17 PaymentGatewayTests, five PaymentPolicyTests and the V29 migration upgrade check. |
| Angular ChromeHeadless | 186 passed |
| Angular lint and production build | Passed. Initial bundle 490.42 kB raw and 109.37 kB estimated transfer. Node reported a nonfatal module-type warning while importing the shared TypeScript manifest. |
| Built HTML and browser metadata | 27 sitemap locations with canonical metadata. Private fallback and three policy drafts marked noindex. |
| [Playwright journey](../frontend/e2e/phase18.cjs) | Passed against the packaged Spring backend, disposable PostgreSQL, Mailpit and headless Chrome. |

The journey covered public registration entry, authenticated route denial, unknown page, desktop menu, drawer, keyboard showcase, FAQ, platform MFA, workspace routing, Enterprise contact, demo, email acknowledgements, consented campaign, annual Starter registration, fresh-session verification, onboarding, plan review, local simulator approval, sales dashboard, operator detail and existing-account sign-in. The external Paystack test checkout was outside this fixture.

**14. Visual review**  
Chrome checked 360, 390, 430, 768, 1024, 1366, 1440 and 1920 CSS pixels across seven surfaces, with no page-width overflow in the matrix. The desktop composition uses the reference's 43/57 split, three-line headline, blue accent, inbox, two actions and channel strip. It keeps the existing LeadsRelay mark and uses local illustrated avatars. The inbox stacks and condenses on mobile. Refinements included typography, preview sizing, plan alignment, feature-aware limit labels, sticky comparison headers and a visible mobile scrolling prompt. The preview uses fictional data.

Two unthrottled local 1440px Chrome samples with reduced motion recorded LCP of 372 ms and 420 ms, with summed unexpected layout shifts of 0.0022 and 0.0013 respectively. The runner observed each homepage until 2.5 seconds after fonts loaded. These are local diagnostics. No Lighthouse, field Core Web Vitals or formal accessibility scores were obtained.

**15. Screenshots**  
The browser script writes local PNG evidence to the ignored repository directory `.tools/phase18/`. Review home-1440.png, home-390.png, navigation.png, drawer.png, showcase.png, pricing-1440.png, comparison.png, comparison-390.png, contact-1440.png, book-demo-390.png, solutions-real-estate-390.png, footer.png, registration.png, billing.png, dashboard.png, platform.png, acquisition.png and enquiry.png. The runner regenerates these from synthetic fixtures.

**16. Reproduction**  
Use JDK 21, Docker, Chrome, Playwright and Node 22.12 or 24. Run the Maven wrapper verify in backend, npm run lint, npm test and npm run build in frontend, then node frontend/e2e/phase18.cjs from the root. The [testing guide](PHASE_18_TESTING_GUIDE.md) covers dependencies, isolated services, commands and release checks.

## Configuration and outstanding work

**17. Environment**  
Set PUBLIC_WEBSITE_URL at frontend build time. Set MARKETING_SALES_WORKSPACE on the server for CRM delivery and keep MARKETING_WORKER_ENABLED enabled for intake, tasks and cleanup. Retain existing database, authentication, encryption, ALLOWED_ORIGIN, mail and platform MFA settings. Registration requires approved TERMS_URL, PRIVACY_URL, TERMS_VERSION and PRIVACY_VERSION. See [.env.example](../.env.example). Payment and dispatch switches remain separate.

**18. Super Admin**  
Review support and registration policy, published commercial settings, trial, default currency and pricing. Configure approved public contact details, internal workspace and both active services, follow-up delay, retention and optional collection switches. A sales workspace administrator must maintain the pipeline, eligible team, rules and capacity. See the [operator guide](PLATFORM_ADMIN_GUIDE.md).

**19. Externally unverified**  
Domain and TLS, CDN behaviour, public crawler indexing, social previews, production email delivery, real channel permissions and external Paystack merchant checkout require controlled environment verification. No production deployment, external message, financial transaction, Git commit or push occurred.

**20. Limitations and decisions**  
Privacy, terms and cookies remain editable drafts requiring business and legal approval. Optional marketing and analytics default off. There is no marketing campaign sender or calendar availability integration. Public body rendering remains client-side. The host must handle true HTTP 404 responses. Analytics estimates consenting sessions and uses retained cohort data. Browser preferences are device-local. Screen reader, cross-browser and hosted performance audits remain open. [Go-live gates](PHASE_18_GO_LIVE_CHECKLIST.md) are separate from local completion.

**21. Suggested commit**

```text
feat(marketing): implement Phase 18 public website, dynamic pricing and customer acquisition workflows
```
