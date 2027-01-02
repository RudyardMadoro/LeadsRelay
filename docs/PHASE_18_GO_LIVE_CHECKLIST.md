# Phase 18 · Go-live gates

These are release-owner checks for a specific environment. Local implementation and tests do not complete them.

## Business, privacy and content

- [ ] Confirm independent LeadsRelay branding, approved domain, channel naming, feature eligibility and all public contact and social details. Keep unconfirmed values empty.
- [ ] Obtain business and professional review of privacy, terms and cookie text including POPIA considerations, processors, retention, deletion, rights requests and direct marketing. Replace draft labels only after approval. Review indexing separately.
- [ ] Publish the approved document URLs and matching versions. Verify registration availability, privacy acknowledgement and optional email consent. Establish suppression and withdrawal handling before any marketing campaign.
- [ ] Approve supported currencies and order, monthly and annual prices, commercial descriptions, trial policy, taxes, visibility, recommendation and quotation path. Recheck unpublished and Legacy exclusions.

## Infrastructure and data

- [ ] Back up the database and rehearse the V29 upgrade, application compatibility and recovery on an isolated copy. Retain migration history. Coordinate rollback with the database owner and preserve queued enquiries.
- [ ] Set PUBLIC_WEBSITE_URL for the production build, ALLOWED_ORIGIN for Spring and correct application URLs. Verify DNS, TLS, cookie policy, reverse proxy, trusted client addresses, request limits, no-store rules and management endpoint isolation.
- [ ] Follow the [SEO deployment guide](PHASE_18_SEO_DEPLOYMENT.md). Test public HTML, private fallbacks, verification, deep links, gateway returns, sitemap, robots and real HTTP status codes.
- [ ] Configure and verify transactional mail, sender identity and delivery monitoring in a controlled environment. Confirm acknowledgements never promise a booking.
- [ ] Keep all demo and sandbox settings disabled outside local tests. Payment enablement remains a separate [Phase 17 decision](PHASE_17_GO_LIVE_CHECKLIST.md). Obtain explicit release approval before any live processing.

## Sales and operations

- [ ] Approve one dedicated internal sales workspace and supply MARKETING_SALES_WORKSPACE. Enable the worker, confirm its effective settings across instances and check daily cleanup.
- [ ] Configure both sales services, pipeline stages, routing rules, team eligibility, capacity, follow-up hours and responsible operators. Verify pending intake, assignment, duplicate review, failure recovery and cross-tenant isolation.
- [ ] Approve retention, analytics and optional marketing choices. Validate the metrics and CSV against synthetic lifecycle records. Confirm the role boundary between platform analysis and CRM access.
- [ ] Monitor failed or old pending intake, outstanding follow-ups, mail retries, failure counters, authentication failures, rate limiting and database growth. Assign owners to investigate unresolved requests and retention exceptions.
- [ ] Run [release testing](PHASE_18_TESTING_GUIDE.md), cross-browser checks, assistive technology review, Lighthouse and staging integration tests. Record sign-off and a rollback contact before release.
