# Phase 18 · Public website

LeadsRelay uses the existing Angular application, session, Inter fonts, Tabler icons and Mantis components. The public site has its own lazy route group and a light layout scoped to `.lr-site`. Its entry point is [marketing.routes.ts](../frontend/src/app/features/marketing/marketing.routes.ts). Edit the [shared content and route manifest](../frontend/src/app/features/marketing/product.ts) to change feature, integration and industry material. The production build reads the same manifest for metadata and discovery.

## Route guide

| URL | Purpose |
| --- | --- |
| `/` | Public homepage, interactive inbox, six showcase tabs, steps and industry links |
| `/product` | Product overview and interactive showcase |
| `/features/{slug}` | shared-inbox, lead-management, sales-pipeline, team-collaboration, automation, reporting |
| `/integrations`, `/integrations/{slug}` | Overview, whatsapp, messenger, instagram, facebook-lead-ads |
| `/solutions`, `/solutions/{slug}` | Overview, real-estate, insurance, education, automotive, construction, financial-services, hospitality, professional-services |
| `/pricing` | Current public offers, interval and currency controls, comparison and billing FAQ |
| `/contact`, `/book-demo` | Sales enquiries and proposed demonstration times |
| `/faq`, `/about` | Product questions and company overview |
| `/privacy`, `/terms`, `/cookies` | Editable policy drafts, excluded from indexing |
| Unmatched public paths | Page not found, with a route back to the site |

The optional startup session probe permits anonymous browsing. An authenticated root visit goes through the existing landing decision, including workspace selection, access restrictions, onboarding and platform administration. Signed-in readers see **Open Dashboard**. The existing signed-in routes for WhatsApp, Messenger and Instagram configuration take precedence. Signed-in readers use `/channels/whatsapp`, `/channels/messenger` and `/channels/instagram` for the corresponding public descriptions. These aliases canonicalise to the public integration paths.

Existing authentication, verification, invitation, billing return and workspace routes retain their guards. See [frontend architecture](FRONTEND_ARCHITECTURE.md). Loading a public shell gives no permission to read workspace data.

## Components and content

- MarketingLayoutComponent contains desktop menus, a native modal drawer, grouped footer, CTA and preference controls. Get Started enters the existing wizard. Optional sales and support details come from the public configuration.
- HomeComponent, ChannelIconComponent, PreviewComponent and ShowcaseComponent use local assets, fictional examples and DOM controls. The preview has no messaging or inbox service. Arrow keys, Home and End move between showcase tabs. The demonstration honours reduced motion.
- DetailComponent renders individual capabilities, integration requirements, industry scenarios, drafts and the missing-page state. FaqComponent uses native disclosure controls.
- PricingComponent and EnquiryComponent read published offers. The latter handles both form types, validation, consent, submission and retry. A demo is a request until staff confirm it.
- VisitorService records limited first-party campaign data when enabled and accepted. MarketingMetadata manages public tags across route changes. AcquisitionComponent runs in the protected platform administration layout.

## Policy and consent review

Review [policies.ts](../frontend/src/app/features/marketing/policies.ts) and the draft label in the detail template with the business owner and qualified counsel. Confirm the legal entity, contact point, purposes, recipient roles, processors, cross-border arrangements, direct marketing and withdrawal process, retention, rights requests, subscriptions and cancellation. Review applicability of the South African [Protection of Personal Information Act](https://www.gov.za/documents/protection-personal-information-act). These are draft texts and make no compliance claim. Set registration URLs and versions only after approval. Revisit indexing and the local preference version when publishing or changing a policy.

Necessary sign-in and registration work with optional tracking declined. Cookie preferences are stored under `lr.preferences.1` with a timestamp for up to 180 days. Rejecting analytics clears the current campaign session. The marketing preference currently loads no advertising code. The separate, initially unchecked email option is shown only if enabled. Each accepted enquiry stores its privacy version, submission time and email marketing choice. There is no automatic marketing enrolment or campaign delivery.

## Operations

Read [public pricing](PHASE_18_PUBLIC_PRICING.md), [acquisition and retention](PHASE_18_CUSTOMER_ACQUISITION.md), [API contracts](PHASE_18_API.md), [SEO and hosting](PHASE_18_SEO_DEPLOYMENT.md), [local verification](PHASE_18_TESTING_GUIDE.md) and the [release gates](PHASE_18_GO_LIVE_CHECKLIST.md).
