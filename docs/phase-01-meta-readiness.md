# Phase 1 pilot and Meta readiness

Checked against public Meta documentation on **10 December 2026**. This is a planning record, not proof of access to any Meta dashboard, asset, permission, review approval, or live credential. No authorised dashboard evidence was supplied or accessed. Never add tokens, secrets, personal contact details, lead answers, or customer data to this repository.

## Decision log

| Decision | Proposed position | Status | Approver / owner | Next action |
|---|---|---|---|---|
| Pilot service provider | One service provider; legal/business name unknown | Pending verification | Product owner (unnamed) approves; pilot sponsor (unnamed) owns | Name provider and sponsor |
| Pilot channel and scope | WhatsApp-first; validate one retained conversation and handover between two reps; other Meta channels readiness-only | Pending verification | Product owner and pilot sponsor | Approve scope and acceptance evidence |
| Pilot people | Workspace Admin, Sales Manager, Pilot Rep A, Pilot Rep B, Reporting Viewer; all names/accounts unknown | Pending verification | Pilot sponsor; Workspace Admin provisions | Nominate at least two authorised reps and backup operator |
| History boundary | Start with conversations captured after LeadsRelay activation; no historical import | Pending verification | Pilot privacy owner and product owner | Approve retention/access policy before customer data |
| Meta integration model | Direct business integration for the named pilot first; assess Meta Tech Provider onboarding before offering multi-customer onboarding | Pending verification | Production approval owner and product owner | Confirm whether LeadsRelay acts only for one owned business or as a provider |
| API version | Target Graph API `v27.0`; review version and changelogs before implementation | Confirmed (documentation only) | Engineering owner | Record endpoint-specific compatibility at connector implementation |

### Product roles and approval authority

| LeadsRelay role | Phase responsibility | Can approve |
|---|---|---|
| Workspace admin | Workspace settings, members, connected-asset configuration | Workspace membership and configuration; not Meta asset ownership |
| Sales manager | Pilot queue, assignment and handover policy | Operational pilot workflow within delegated scope |
| Sales representative | Handle assigned leads; proposed Pilot Rep A and Pilot Rep B | Their test execution evidence, not access or production launch |
| Reporting viewer | Read aggregate pilot results only | Report acceptance when delegated |

| Meta responsibility | Required holder | Can approve / perform |
|---|---|---|
| Business portfolio admin | Named person at pilot provider (unknown) | Business assets, people/partners, verification workflow |
| App admin | Named LeadsRelay engineering/operations owner (unknown) | App roles/settings and test operators |
| Asset owner | Named owner per Page, WABA, phone, form, and Instagram account (unknown) | Asset assignment and business authorisation |
| Test operator | At least two authorised app/test users (unknown) | Test interactions within their granted role |
| Production approval owner | Named business/privacy owner (unknown) | Production launch after review, verification, legal and operating checks |

Product approval does not substitute for a Meta business/app/asset grant. The production owner must verify the current dashboard requirements at the time of submission.

## Cross-channel readiness matrix

Status vocabulary: **Confirmed** means supported by the linked public documentation or repository evidence; it does not mean the team owns an asset. **Pending verification** means evidence or a decision is missing. **Blocked** means a known prerequisite prevents the next stated step. **Not applicable** must include a reason.

| Channel | Intended use and proposed path | Test readiness | Production readiness | Owner / next action / evidence |
|---|---|---|---|---|
| WhatsApp Cloud API | First pilot: inbound customer message, eligible rep reply/template, and delivery/read/failure status. Cloud API through a Meta app, business portfolio, WABA and phone-number ID; `v27.0`. | Pending verification — no app, WABA, test/production phone, or authorised recipient evidenced | Blocked — business arrangement, assets, access, review/verification and operating approval unknown | Business portfolio admin + app admin: inventory assets and run Meta test-number flow. [Overview](https://developers.facebook.com/documentation/business-messaging/whatsapp/overview/) |
| Facebook Lead Ads | Later phase: Instant Form webhook then authorised retrieval of submitted answers; no conversation implied. Marketing/Graph API `v27.0`. | Pending verification — Page, form, advertiser/test role, lead access and test lead absent | Blocked — Advanced Access/App Review and Business Verification evidence absent | Page owner + app admin: identify Page/form and verify `has_lead_access`. [Lead Ads](https://developers.facebook.com/docs/marketing-api/guides/lead-ads/v2.9/), [test leads](https://developers.facebook.com/docs/marketing-api/guides/lead-ads/testing-troubleshooting/v2.9/) |
| Facebook Page Messenger | Later phase: Page-scoped inbound thread and eligible human reply. Messenger Platform/Graph API `v27.0`. | Pending verification — Page, Page token holder, app roles/testers, subscriptions absent | Blocked — public-use review/access and business/asset approval unverified | Page owner + app admin: nominate testers, grant Page task, subscribe Page and prove test inbound/reply. [Quick start](https://developers.facebook.com/docs/messenger-platform/getting-started/quick-start), [Messenger webhooks](https://developers.facebook.com/docs/graph-api/webhooks/getting-started/webhooks-for-messenger/) |
| Instagram messaging | Later phase: professional-account DM and eligible reply. Proposed **Instagram API with Instagram Login** at `graph.instagram.com`, avoiding a linked Page unless asset constraints select Facebook Login instead. | Pending verification — eligible professional account, login path, test users and subscriptions absent | Blocked — Advanced Access/review, business verification and production approval unverified | Instagram asset owner + app admin: confirm account eligibility and choose login path. [Instagram messaging](https://developers.facebook.com/documentation/business-messaging/instagram-messaging/), [platform changelog](https://developers.facebook.com/docs/instagram/platform/instagram-api/changelog/) |

## Channel evidence checklists

### WhatsApp Cloud API

- Assets and verification: Meta app, business portfolio, WABA, test phone number, intended production phone number, and explicitly authorised test recipients are all **Pending verification**. Asset IDs belong in a controlled operations record, not this public repository.
- Test flow: verify the app dashboard test number can send to an added recipient; send inbound from that recipient; verify the WABA/phone subscription receives message and status events. Inbound messages and delivery status require webhook subscriptions. Outbound free-form replies are limited by the current customer-service window; outside it, use an approved template. Template review/status and opt-in evidence remain operational prerequisites.
- Permissions/access: determine exact system-user/user token model and required WhatsApp permissions during app setup; commonly `whatsapp_business_messaging` for messaging and `whatsapp_business_management` for WABA/template management. Do not mark connected until the token can read the intended asset and a signed/expected webhook reaches the test endpoint.
- Credentials: business portfolio admin owns the asset; a named app/operations owner owns secret storage, system-user token lifecycle, rotation/revocation and renewal monitoring. No owner is named: **Blocked for production**.
- Production: public docs present both business use and Tech Provider onboarding. If LeadsRelay onboards client businesses at scale rather than operating a single business-owned integration, evaluate and complete the current Tech Provider/embedded-signup requirements. Business verification, app review/Advanced Access, approved display name/phone, billing/payment readiness, live-mode configuration, privacy terms and production operations must be verified in the dashboard; none is evidenced.

### Facebook Lead Ads

- Assets: Page, ad account relationship, published test Instant Form, app, Page access token and Leads Access Manager assignment are **Pending verification**.
- Test access: the operator needs advertiser-or-higher Page access for the test-lead endpoint; create/read a test lead, observe `leadgen`, fetch `/{lead-id}`/form answers, and use `has_lead_access` to diagnose the user/app grant. Meta documents one test lead per form until deleted.
- Permissions: public retrieval guidance lists `leads_retrieval`, `pages_manage_ads`, `pages_show_list`, `pages_read_engagement`; `pages_manage_metadata` is needed for webhook setup, and ad-level fields may require `ads_management`. Confirm the minimum against the chosen endpoints and request only that set.
- Webhooks: configure an HTTPS callback, subscribe the app to the Page `leadgen` field, and separately verify authorisation to fetch the actual submitted answers; a notification alone is not the lead record.
- Credentials: Page/business asset owner controls Leads Access Manager. App operations owns secure Page/system-user token renewal and revocation monitoring. Both owners are unknown.
- Production: Meta's Lead Ads guide states lead retrieval needs App Review for `leads_retrieval` and `pages_manage_ads`, followed by Business Verification. Development-mode access is restricted; Live mode/approved access and Page grants must be demonstrated. **Blocked** until those dashboard records exist.

### Facebook Page Messenger

- Assets: a business Page and authorised people with the Page `MESSAGING` task, a Meta app, Page access token, and at least two app-role/test accounts are **Pending verification**.
- Test access: before public approval, Meta documents interaction only with Facebook accounts holding app Administrator, Developer or Tester roles. Verify each tester can message the selected Page, that `messages`/`messaging_postbacks` events reach the callback, and that an eligible reply reaches the same Page-scoped user.
- Permissions/subscriptions: request the minimum current permissions, expected to include `pages_messaging` plus Page discovery/subscription permissions such as `pages_show_list` and `pages_manage_metadata`; verify exact endpoint requirements in the dashboard/reference. Subscribe the app webhook fields and the Page itself.
- Outbound: design for the current standard messaging window and permitted tags/opt-ins; do not assume assignment grants send eligibility. Marketing messages or Human Agent features require their own current eligibility/permission.
- Credentials: Page owner authorises the Page; named app operations owner rotates/revokes Page tokens and monitors access. Owners unknown.
- Production: Quick Start identifies App Review for public Messenger use; verify Advanced Access, business verification where prompted, app Live mode, privacy/data-use requirements and Page authorisation. No evidence exists: **Blocked**.

### Instagram professional messaging

- Path decision: prefer Instagram API with Instagram Login for an eligible professional account; Meta documents that this path no longer requires a Facebook Page and uses `graph.instagram.com` with `instagram_business_basic` and `instagram_business_manage_messages`. If the pilot selects Facebook Login instead, document and verify the required linked Page, Page permissions/token, and `graph.facebook.com` path. Do not mix grants between paths.
- Assets/test: eligible professional account, chosen login configuration, app/test users, access token and webhook fields are all **Pending verification**. Verify a tester can DM the professional account, receive subscribed message events, and receive an eligible response.
- Permissions/access: for the proposed Instagram Login path, request `instagram_business_basic` and `instagram_business_manage_messages` at the access level required for accounts outside app roles. Configure messaging webhook subscriptions in the dashboard and account subscription flow. Recheck exact field names during implementation.
- Outbound: enforce the current messaging window and supported entry-point extensions; Meta's October 2026 changelog says click-to-Messenger/Direct conversations may extend up to seven days while other entry points remain 24 hours. Treat special tags, handover and routing as separate gated capabilities.
- Credentials: Instagram asset owner authorises the professional account; app operations owns encrypted token storage, expiry/reconnect and revocation monitoring. Owners unknown.
- Production: verify App Review/Advanced Access for messaging permissions, business verification if required by the app/business flow, Live mode/account authorisation, privacy/data-use obligations and any provider onboarding for client accounts. **Blocked** pending dashboard evidence.

## Documentation findings versus actual evidence

Public documentation confirms that Graph API versions are explicit and that `v27.0` is current on the checked date ([versioning](https://developers.facebook.com/docs/graph-api/guides/versioning), [version list](https://developers.facebook.com/docs/graph-api/changelog/versions)). Generic webhooks require a valid HTTPS endpoint; the Webhooks product itself does not require review, but live notifications respect approved permissions and asset grants ([Webhooks](https://developers.facebook.com/docs/graph-api/webhooks/)). These are documentation findings only.

Actual dashboard evidence remains **Pending verification** for every app, business, asset, user/role, permission/access level, subscription, token-health record, review, business verification and Live-mode setting. Evidence should be a redacted screenshot/export or controlled ticket link showing asset name/ID suffix, account owner, date and observed state—never a credential or customer payload.

## Readiness gates

- Test-ready per channel: named owner and two operators; segregated test asset; least-privilege grant; webhook subscription; inbound proof; eligible outbound proof where applicable; credential/reconnect owner; redacted evidence.
- Production-ready per channel: test-ready plus legal/privacy/retention approval; production asset; business verification/review/Advanced Access/Live mode as required by the selected path; support/incident owner; credential rotation; monitoring; rollback; current API/version review.
- Engineering foundation completion is independent of these access gates. No Meta asset, access grant, review submission or credential was changed in Phase 1.

