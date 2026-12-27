# Phase 11 progress — Facebook Messenger

## Implementation status

The repository contains the Messenger integration, setup guide, API reference and local test fixtures. Live Meta validation and production approval remain open. No deployment, production app configuration, customer communication, Git commit or push was performed.

The requirements review covered META-03, INT-01 through INT-06 and the Messenger portion of AT-04. The earlier phases provide workspace IAM, lead and queue access, customer history, handover, tasks, reminders, inbox cursors, verified webhook jobs, private storage, durable send intents and Page integration. The gaps were browser authorisation, independent Page capabilities, phone-free contact intake, Page-specific identity, multiple media parts and Messenger-specific window and delivery rules.

## What changed

- **Page administration.** Added Facebook Login, server-side Page discovery, multiple selection, token checks, app and Page subscription verification, reauthorisation, local disconnect and redacted health counters. Page ownership survives disconnect. The shared Page client preserves subscriptions used by other capabilities.
- **Capture.** Added encrypted, independently routed Messenger items to the existing Page callback. Added Page-scoped contacts, conversation matching, attribution, new opportunities, review, external Page replies and private media processing. Customer profile enrichment follows durable capture. The workspace unread badge uses existing read cursors and current access.
- **Replies.** Extracted the shared outbound store and introduced provider routing. Messenger checks the current grant, Page, PSID, assignment, opt-out, content and 24-hour window on the server. The worker checks again before delivery. It correlates message IDs, echoes, explicit receipts and read watermarks, and retains uncertain sends for reconciliation.
- **Frontend.** Added guarded Mantis Page settings and updated the existing inbox and lead views with Page filters, server-side search, profile and Page labels, attachment previews, eligibility explanations, external reply labels, delivery feedback and linking. The same thread retains access to notes, tasks, assignment and pipeline actions.
- **Database.** V15 reserves Facebook Pages across capabilities and stores authorisation state. V16 extends the shared inbox, identities, channel-only contacts and attachment parts. V17 records Messenger preferences, delivery watermarks and send-time recipient snapshots. Applied V1–V14 files are unchanged.

The [architecture and API reference](PHASE_11_FACEBOOK_MESSENGER.md) lists all changed routes and data flows. [Setup](FACEBOOK_MESSENGER_SETUP.md) documents the server environment, OAuth URLs, permissions, subscription fields and review process. [Testing](FACEBOOK_MESSENGER_TESTING.md) gives runnable commands, fixtures and the manual pilot.

## Acceptance checklist

| Acceptance area | Evidence and scope |
|---|---|
| Authorised Page selection, multiple Pages and independent Lead Ads | Local OAuth and Graph tests cover grant validation, subscription union in both orders, revocation, workspace ownership, reconnect and disconnect |
| Durable signed capture and recovery | Tests verify valid and invalid challenges and signatures, batched events, unknown and disconnected Pages, concurrent duplicates, retry and audited replay |
| New and returning customers | PostgreSQL tests cover contact creation, two identical names, same PSID on two Pages, profile fallback, first-touch attribution, later referrals, active leads, closed history and review |
| META-03 isolation | Two workspaces receive distinct messages with identical PSIDs and message IDs. Each sees only its own inbox. The mock Send API receives the Page-specific credential and correct recipient for each reply |
| AT-04, Messenger portion | An in-window response succeeds. Window expiry blocks a queued request. A new qualifying message restores eligibility. An opt-out or missing authorisation blocks a send. No Instagram change was included |
| Delivery integrity | Duplicated request IDs, external and own echoes, early receipts, late lower statuses, rate limits, timeout ambiguity, attachment checks and private downloads are exercised |
| Assignment and continuity | Handover tests check ownership, note continuity, reply restrictions and attachment denial for the previous owner. Shared task, ownership and activity suites provide regression coverage |
| Frontend and regressions | See verification below |
| Live Page pilot, App Review, business verification and public access | Pending external evidence. No live send or live webhook is claimed |

## Verification

| Check | Result |
|---|---|
| Backend, Java 21 and Testcontainers PostgreSQL 17.7 | Passed `mvnw.cmd --batch-mode clean verify` on 27 December 2026. All 143 tests passed with 0 errors, failures or skips. Flyway reached V17 and Spring Boot packaged the application JAR |
| Messenger-only backend coverage | 34 passed across 11 inbound, 9 outbound, 5 Page lifecycle and 9 Graph Send API cases |
| Angular ChromeHeadless | 109 passed, including the Messenger settings, conversation filters, unread counts, protected file UI, linking, opt-out and reply paths |
| Responsive inbox | ChromeHeadless checked container widths of 375, 820 and 1280 px for list, back navigation, lead context and toggle visibility |
| Frontend lint and TypeScript | Passed `npm run lint` and `tsc --noEmit` for both `tsconfig.app.json` and `tsconfig.spec.json` |
| Production frontend build | Passed `npm run build` under Node 22.22.0. Initial total 491.64 kB, estimated transfer 107.86 kB |
| Repository checks | `git diff --check` passed. Local documentation links resolve. The PowerShell examples parse successfully |

Regression coverage passed for WhatsApp initiation, inbound capture, templates and replies, Facebook form mapping, lifecycle and restart recovery, manual intake, IAM, shared inbox, assignment, notes, tasks, and migration compatibility.

An earlier full run timed out while Testcontainers was starting PostgreSQL for `FacebookRestartIntegrationTests`. The same restart test passed on the clean rerun without a test change. The test suite uses disposable databases, loopback HTTP servers and synthetic credentials. It does not exercise real Meta app grants or actual customer devices.

## Rollout and outstanding checks

1. Supply the existing Meta app ID, secret, verification token, stable environment and private encryption key. Use `META_API_VERSION=v27.0` and configure `MESSENGER_REDIRECT_URI`. Set `MESSENGER_LOGIN_CONFIG_ID` for a configured Login for Business flow. Leave `MESSENGER_PRODUCTION_APPROVED=false` for development. `MESSENGER_ATTACHMENTS_ENABLED` controls outbound media. `OUTBOUND_DISPATCH_ENABLED` is shared with WhatsApp and defaults off.
2. Enable Messenger, grant `pages_show_list`, `pages_manage_metadata` and `pages_messaging`, and verify the Page callback and subscriptions. Page pictures use an existing `pages_read_engagement` grant only if present.
3. Run the authorised two-Page pilot with test users, including actual device delivery, media, referral fields, external replies and the Lead Ads coexistence check. Verify desktop, tablet and mobile rendering with representative data. Retain redacted results, the Page owner and approval evidence.
4. Confirm business verification, Advanced Access and App Review requirements for the actual app. Review deployment security, data retention, backup and key management. The pre-existing Spring security configuration disables framework CSRF validation. OAuth state is single-use and session-bound. Review the broader cookie and origin configuration before a public rollout.
5. If a send remains uncertain and no correlated echo arrives, a human must check the Page history. If a signed attachment link expires, request another copy. Disconnect stops local routing and clears the local Page credential. It leaves the shared Meta app subscription in place.

**Readiness** — Suitable for a controlled pilot after external configuration. Production readiness requires external approval and real Page evidence.

**Suggested commit** — `feat(messaging): integrate Facebook Messenger Pages with the shared inbox`
