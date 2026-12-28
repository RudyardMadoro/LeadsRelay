# Phase 12 testing and acceptance

[Setup](INSTAGRAM_SETUP_GUIDE.md) · [Architecture and API](PHASE_12_INSTAGRAM_MESSAGING.md) · [Readiness](PHASE_12_PROGRESS.md)

## Local verification on 28 December 2026

| Check | Actual result |
|---|---|
| Java 21, Maven wrapper, Spring Boot | `clean verify` passed. 173 tests across 24 suites, 0 failures, errors or skips. Executable JAR packaged |
| PostgreSQL 17.7 Testcontainers and Flyway | Fresh databases migrated through V18. The compatibility test upgraded a populated V8 schema through V18 and retained representative IDs, task, reminder, lead and thread links. Application startup reported no pending migrations |
| Instagram account tests | 6 passed, covering session, actor and workspace state, expiry, consent, grants, wrong app or Page, professional eligibility, shared subscriptions, revocation, reconnect and feature flags |
| Instagram inbound tests | 13 passed, covering signed verification, multiple accounts and entries, malformed siblings, concurrent duplicates, recovery, missing profiles, cold handles, lead review, first touch, changes, private media and transfer |
| Instagram outbound tests | 7 integration and 4 provider cases passed in the shared Messenger suites. Includes quoted text and files, upload grants, byte limits, Page relinking, suspended members, opt-outs, window boundaries, receipts, uncertainty and rate limits |
| Angular application | 120 ChromeHeadless tests passed, including 11 new Instagram cases. Lint and TypeScript checks for both configurations passed |
| Angular production build | Passed on Node 24.22.3. Initial bundle 492.00 kB, estimated transfer 107.98 kB |
| Live Meta pilot | **Not run.** No live credentials, app permissions, public endpoint, test-device receipt or review approval were verified |

The backend used disposable databases, mocked clients and loopback HTTP responses. The [sanitised batch](../backend/src/test/resources/meta/instagram-batch.json) contains two synthetic accounts sharing an IGSID and message ID. The tests sign original fixture bytes and intentionally tamper with a signed request. Synthetic IDs, credentials and provider responses are test-only. The Angular suite uses fixture responses and a real headless browser.

Regression suites passed for IAM, contacts, manual intake, ownership, handover, notes, tasks, reminders, shared inbox, WhatsApp capture, replies, initiation and templates, Facebook forms, mapping and recovery, Messenger authorisation, inbound processing and sending. Early runs exposed a constructor dependency on mocked client state, a test that assumed all profiles fit one worker batch, and missing task data in a UI fixture. Those issues were corrected before the final passing runs.

### Reproduce locally

Use Docker Desktop with Linux containers, a JDK 21 installation, Node 24 and the repository's locked frontend dependencies. These commands do not require a live Meta app.

```powershell
Set-Location C:\codes\LeadsRelay\backend
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21.0.10'
.\mvnw.cmd --batch-mode clean verify
Set-Location ..\frontend
npm.cmd ci
npm.cmd run lint
.\node_modules\.bin\tsc.cmd --noEmit -p tsconfig.app.json
.\node_modules\.bin\tsc.cmd --noEmit -p tsconfig.spec.json
npm.cmd test
npm.cmd run build
Set-Location ..
git diff --check
```

For a focused backend rerun use `.\mvnw.cmd "-Dtest=InstagramAccountIntegrationTests,InstagramInboundIntegrationTests,MessengerOutboundIntegrationTests,MessengerSendClientTests" test` from `backend`. The shared send suites also exercise Messenger. The full build additionally covers the migration and existing channel regressions.

## Manual pilot

All boxes below are **pending live execution**. Use only approved test assets, two workspaces, one test administrator per workspace with the relevant sales permissions, two sales representatives and consenting test recipients. Follow the [setup guide](INSTAGRAM_SETUP_GUIDE.md). Inspect other pending queues before enabling the shared dispatcher. Retain redacted timestamps, connection IDs, correlation IDs, expected versus observed results and who witnessed each check. Exclude secrets, message bodies and media URLs.

- [ ] **1. New enquiry.** From the test device, DM the selected account. Verify receipt and completion, a single contact and New lead with Instagram source, the correct business handle and an unread badge. Assign the lead, open the thread and reply. Confirm receipt on the device. Separately message a Messenger Page for AT-04 and confirm the two routes stay separate.
- [ ] **2. Returning customer.** Send another message with an image and a voice clip. Expect one contact and the same open opportunity, ordered history, protected previews and an updated badge without a full refresh. Repeat after closing the lead and confirm review instead of reopening it.
- [ ] **3. Handover.** Representative A replies, adds a note and creates a follow-up task. Transfer ownership and the task to B without retaining A. Verify B sees all authorised history and replies through the same account. A must lose thread and saved attachment URL access.
- [ ] **4. Unsupported content.** Send a story mention, a shared post and another supported DM. Check references or explanatory placeholders with timestamps. Unsend an earlier file and confirm the placeholder replaces it and its previous private URL stops working. Use the automated fixture for unavailable formats the test client cannot produce.
- [ ] **5. Expired eligibility.** Wait until the latest qualifying interaction is at least 24 hours old. Verify the composer explains expiry and a direct POST to the thread replies endpoint is rejected. A read, echo or staff action must not restore access. A new customer DM should restore it. The automated clock test also covers the exact boundary during queued dispatch.
- [ ] **6. Connection failure.** In an approved test app revoke the test grant or use an expired grant. Run **Test connection**, verify the diagnostic and blocked sends, and confirm historical access. Reauthorise the same account and check eligibility again. Disconnect and reconnect without duplicate threads.
- [ ] **7. Duplicate webhook.** Redeliver the same signed test fixture in an isolated harness. Verify one stored message, one enquiry activity, a single unread increment and no duplicate lead. For a quarantined routed event, fix the cause, replay with a reason and verify the audit record. Replaying a completed or unsupported item must fail.
- [ ] **8. Workspace isolation.** Connect separate accounts in A and B and send unique test DMs to each. Check lists, activity, files, diagnostics and ownership. Attempt cross-workspace reads, media fetches, sends, replays and reconnects with the other session. Verify rejection and no new side effects.
- [ ] **9. Manual handle.** Save a manual enquiry with a username. Check that no direct address or send button is created for that handle. After the customer DMs the business, verify the identity independently. Have an authorised administrator link the verified thread to the correct open lead with a reason. Confirm a subsequent DM reaches that thread and an eligible representative can reply.

### Additional operational checks

Check desktop, tablet and phone widths. Verify token expiry, opt-out and reconsent, account filters, emoji, reply references, a permitted attachment, echo reconciliation and real read receipts where available. Inspect application and proxy logs for safe diagnostics. Use a simulated timeout in the test harness for ambiguous sends. Never force a repeat customer send to prove deduplication.

## Production gate

- [ ] Record app and asset ownership, Page linkage, message access, selected scopes and data-access expiry.
- [ ] Confirm the HTTPS redirect and challenge, all selected dashboard fields, linked Page installation, conversation routing and a signed delivery.
- [ ] Complete the required business verification, App Review, Advanced Access and app mode changes. Obtain recorded operator approval.
- [ ] Pass the scenarios above and retain redacted device and operational evidence. Confirm existing Messenger, Lead Ads and WhatsApp behaviour on approved assets.
- [ ] Review cookie security, the existing framework CSRF configuration, origins, log redaction, encryption-key rotation, retention, deletion and backup recovery.
- [ ] Name the on-call owner for quarantines, failed media, expired grants and uncertain sends. Test the shared pause switch in isolation. Keep production approval and dispatch disabled until the gates are satisfied.
