# Verify Facebook Messenger

## Local checks with no Meta credentials

Run from the repository root with JDK 21, Docker Desktop, Chrome and the project's Node version. The backend tests use disposable PostgreSQL databases and mocked clients or a loopback Graph server. Do not load a live `.env` for these commands.

```powershell
Set-Location backend
.\mvnw.cmd --batch-mode "-Dtest=Messenger*" test
.\mvnw.cmd --batch-mode clean verify
Set-Location ..\frontend
npm ci
npm run lint
npx tsc -p tsconfig.app.json --noEmit
npx tsc -p tsconfig.spec.json --noEmit
npm test
npm run build
```

The [sanitised two-Page batch](../backend/src/test/resources/meta/messenger-batch.json) uses the same PSID and first message ID on both Pages. The test maps Page IDs to isolated fixture connections. Page 10001 has an ad enquiry and a quick reply. Page 10002 has a different enquiry. The timestamps are deliberately fixed. The reply tests use a controlled clock and fresh messages.

| Check | Test and required observation |
|---|---|
| META-03 | `MessengerInboundIntegrationTests.meta03TwoWorkspacesSamePsidAndMidBatchedSignedInboxUnreadSearchAndIsolation` confirms two independent inboxes, separate unread counts and denied cross-workspace reads. The same-workspace test proves Page scoping within a tenant |
| AT-04, Messenger | `MessengerOutboundIntegrationTests.at04AndMeta03SamePsidAndMessageIdOnTwoPagesReplyThroughTheirOwnWorkspace` verifies the two different Page IDs and credentials at dispatch, deduplication and acceptance. `at04WindowExpiresBeforeDispatchAndOnlyCustomerInteractionRestoresIt` checks the restriction and recovery |
| Connections | `MessengerPageIntegrationTests` covers OAuth state, Page selection, scopes, verification, revocation, disconnection, both orders of Lead Ads coexistence and workspace ownership |
| Webhooks and intake | `MessengerInboundIntegrationTests` checks raw signatures, mixed batches, unknown assets, duplicates, out-of-order first touch, profile failure, distinct identities, referral fields, closed leads, review and replay |
| Files and handover | The multi-attachment test checks safe placeholders, a transient download, private retrieval, prior owner denial and retained notes. Outbound tests recheck policy after upload |
| Reliability | `MessengerSendClientTests` exercises Graph requests against a local server. `MessengerOutboundIntegrationTests` covers block reasons, rate limits, uncertain sends, echoes and receipt ordering |

## Inspect the callback locally

Use this only on a local, isolated test backend. Set `META_APP_SECRET` and `META_WEBHOOK_VERIFY_TOKEN` to dedicated synthetic test values in the backend and shell. Keep `OUTBOUND_DISPATCH_ENABLED=false`. These commands post only to loopback. The endpoint stores an unowned Page as an unrouted quarantine item. The automated tests are the reproducible way to exercise owned routing without OAuth.

```powershell
$callback = 'http://localhost:8080/api/webhooks/meta/facebook'
$verify = [uri]::EscapeDataString($env:META_WEBHOOK_VERIFY_TOKEN)
Invoke-RestMethod -Uri "$callback`?hub.mode=subscribe&hub.challenge=12345&hub.verify_token=$verify"
$path = Resolve-Path 'backend/src/test/resources/meta/messenger-batch.json'
$body = [IO.File]::ReadAllBytes($path.Path)
$key = [Text.Encoding]::UTF8.GetBytes($env:META_APP_SECRET)
$mac = [Security.Cryptography.HMACSHA256]::new($key)
try {
  $digest = [Convert]::ToHexString($mac.ComputeHash($body)).ToLowerInvariant()
} finally {
  $mac.Dispose()
}
$headers = @{ 'X-Hub-Signature-256' = "sha256=$digest" }
Invoke-RestMethod -Method Post -Uri $callback -Headers $headers -ContentType 'application/json' -Body $body
```

Expect the challenge `12345`, then a receipt with three independently stored items on first use. Repeat the same bytes to see deduplication. A changed body under the old signature must return HTTP 401. Never paste the secret, token, signed URL or raw customer data into an issue.

## Authorised two-Page pilot

1. Follow the [setup guide](FACEBOOK_MESSENGER_SETUP.md) with a test app and role accounts. Use two different workspaces and Pages A and B. Record the expected owners, test identities and prior outbound switch setting. Check that each workspace has its own sales user.
2. Connect Page A to workspace A and Page B to workspace B. Verify both. Attempting to claim Page A in B must fail even if one administrator belongs to both workspaces. Enable Lead Ads on A and confirm the existing form subscription survives.
3. Send a distinct text and image from an authorised customer to each Page. Filter by Page in the shared inbox. Confirm each workspace sees only its own conversation, lead, unread indicator, attachment and Page name. A copied conversation or attachment link must fail under the other workspace's session. Read one thread and check the other member's unread count.
4. Claim each New lead, add a note and task, and reply with a short unique phrase and an authorised file during the open window. Verify on the receiving devices that each reply comes from the expected Page. Record provider acceptance independently of any later delivery and read evidence. Check that own echoes do not duplicate the bubble.
5. Reply externally from the Page and confirm a single external message. Transfer the lead. The next owner should see the message history, original attribution, note and task. An earlier owner without collaborator access should lose access.
6. Test an ad or referral link with a test reference, then a second referral. Verify the original attribution and later event separately. Send a stop keyword and confirm a blocked reply. Test expiry with the controlled-clock test or an actual expired thread. A Page reply, receipt or staff note must never extend the deadline.
7. Review webhook failures and replay only an authorised, repaired item with a reason. For an uncertain send, check the Page conversation and correlation ID before taking any action. Disconnect Messenger on A and test an authorised Lead Ads submission. Verify the form still works and no new Messenger delivery routes into A.
8. Restore the prior dispatch setting, review the pilot audit events and capture redacted results. Record external verification separately from automated results. No Instagram scenario is part of this phase.
