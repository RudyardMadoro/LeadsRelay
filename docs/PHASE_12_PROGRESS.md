# Phase 12 implementation report — Instagram professional messaging

## 1. Executive summary

Instagram professional accounts now share the LeadsRelay inbox, contact and lead workflow, private storage and durable outbound queue. Local verification passed. Meta account access, device delivery and production approval remain open.

## 2. Repository assessment

The requirements review covered META-04, INT-04, LEAD-04 and AT-04. No repository `AGENTS.md` was found. The earlier Meta readiness plan proposed Instagram Login provisionally. Phases 10 and 11 subsequently established Page ownership, subscription protection, Facebook Login, recovery, profile and attachment handling. The gaps were Instagram-specific asset selection, routing, IGSIDs, content changes, send limits, diagnostics and UI support.

## 3. Architecture

Reuse the shared inbox, assignment policy, review queue, read cursors, audit records, media worker, retry scheduler and send records. Route from an enabled account and verified customer identity. No independent Instagram inbox or message table was added.

## 4. Login decision

Use Facebook Login with the linked Page for Business and Creator accounts. This allows the existing Meta app and Page access model to be reused and isolates each capability's credential. Accounts without a linked Page require a different integration and are outside this implementation. See the [approach and constraints](PHASE_12_INSTAGRAM_MESSAGING.md).

## 5. Backend

The Spring services support browser consent, account selection, health checks, disconnect and reconnect, encrypted signed-event recovery, scoped identity matching, private files, referral history, content updates, eligibility and dispatch. Administrative changes and outbound outcomes use existing audit and timeline records. Duplicate deliveries and send submissions are idempotent. Uncertain sends require reconciliation.

## 6. Frontend

The Angular Mantis application adds administrator settings and extends the existing inbox, conversation picker, lead and contact screens. The thread displays protected media, references, reactions, unsent content, delivery evidence and restriction reasons. It retains notes, tasks, assignment and stage actions. Manual handles remain separate from verified identity.

## 7. Database

[Flyway V18](../backend/src/main/resources/db/migration/V18__instagram_professional_messaging.sql) extends existing entities, guards account and linked Page ownership, stores separate OAuth grants and supports pending message changes. No earlier migration was edited.

## 8. API changes

The two app-level routes are `/api/integrations/instagram/callback` and `/api/webhooks/meta/instagram`. Workspace management uses `/api/workspaces/{wid}/integrations/instagram`. The existing inbox, preference, failure, replay, review, manual lead and attachment routes have been extended. The [HTTP reference](PHASE_12_INSTAGRAM_MESSAGING.md#http-contract) includes methods, parameters and roles.

## 9. Configuration

The four new examples in [the environment template](../.env.example) are `INSTAGRAM_REDIRECT_URI`, `INSTAGRAM_LOGIN_CONFIG_ID`, `INSTAGRAM_PRODUCTION_APPROVED` and `INSTAGRAM_ATTACHMENTS_ENABLED`. The app, encryption key, Graph version, validation token, retry limits and shared dispatch switch use existing settings. Production approval and dispatch default off.

## 10. Automated verification

On 28 December 2026 the clean Maven build passed 173 tests with no failures, errors or skips. The backend packaged successfully. Flyway migrated fresh and populated test databases to V18. The 120 ChromeHeadless tests, Angular production build, lint and both TypeScript checks passed. See [test results and commands](PHASE_12_TESTING.md).

## 11. Regressions

The full suites passed for WhatsApp inbound, outbound, templates and initiation, Facebook Lead Ads, Messenger, IAM, contacts, manual leads, shared inbox, assignment, notes, follow-ups and handover. Live coexistence on a real shared Page is pending.

## 12. Manual testing

Follow the [nine acceptance scenarios](PHASE_12_TESTING.md#manual-pilot) with two isolated workspaces, approved assets and consenting test recipients. Verify actual device delivery separately from server acceptance. No real messages were sent during implementation.

## 13. Meta configuration still required

Use the [setup guide](INSTAGRAM_SETUP_GUIDE.md) to provision the app, a linked professional account, administrator and tester access, exact HTTPS URLs, permissions, webhook fields, Page installation and secure credentials. Confirm conversation routing and required reviews before enabling production.

## 14. Limitations

The reply window is restricted to 24 hours from a qualifying customer interaction. No exceptions or unsolicited messages are enabled. Outbound media uses one supported file at a time. Shared and ephemeral content uses references and placeholders. Profile and subscription fields depend on provider access. An unknown outcome without a matching provider ID requires manual inspection. Dashboard configuration and actual provider delivery have not been exercised.

## 15. Definition of done

Checks below refer to local code and automated evidence. Provider-dependent items are listed separately.

- [x] Eligible account discovery and connection with mocked Graph responses
- [x] Workspace-scoped connections and reserved assets
- [x] Raw webhook authentication
- [x] Inbound DM processing with signed fixtures
- [x] Supported private media capture and display
- [x] Unsupported and unavailable content placeholders
- [x] Contact and opportunity creation, matching and review
- [x] Duplicate lead and message prevention
- [x] Instagram in the shared inbox
- [x] Eligible replies through the real adapter against test endpoints
- [x] Server-side rejection of ineligible replies
- [x] Scoped Instagram identities
- [x] Supplied referral and advertising metadata
- [x] History, note and task continuity through transfer
- [x] Connection failures and recovery controls
- [x] Safe retry and audited replay
- [x] Workspace and assignment isolation
- [x] Successful test database migrations
- [x] Passing automated test suites
- [x] Passing frontend and backend builds
- [x] Existing channel regression suites
- [x] Setup and testing documentation
- [x] Outstanding live verification recorded
- [ ] Live account connection, signed Meta delivery and verified device receipt
- [ ] Production approvals and operational sign-off

## 16. Readiness assessment

| Area | Status |
|---|---|
| Code implementation | Implemented in the working tree |
| Automated verification | Passed locally with disposable databases, mocked responses and browser tests |
| Live Meta verification | Pending an authorised pilot |
| Production | Blocked on live evidence, access approvals and deployment review |

## 17. Suggested commit message

`feat(messaging): integrate Instagram professional accounts with the shared inbox`

No commit, push, deployment, merge or live Meta configuration change was performed.
