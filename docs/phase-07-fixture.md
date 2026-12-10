# Phase 7 local fixture flow

The fixture connector proves the common signed-webhook and inbox path without live provider credentials. It deliberately does not send outbound messages.

1. Start PostgreSQL, backend, and frontend using the root README. Set `FIXTURE_WEBHOOK_SECRET` to a non-default local value.
2. Sign in as a workspace member with `MANAGE_SALES`, then create a fixture connection:

   `POST /api/workspaces/{workspaceId}/integrations/fixture`

   Body: `{"appEnvironment":"local","assetId":"asset-a","name":"Local fixture"}`
3. Save this UTF-8 JSON body exactly:

   `{"items":[{"eventId":"demo-1","assetId":"asset-a","messageId":"message-1","participantId":"+27820000001","customerName":"Demo customer","channel":"WHATSAPP","contentType":"TEXT","body":"Please tell me more","marketingChannel":"FACEBOOK_AD","campaign":"Summer","occurredAt":"2026-12-10T10:00:00Z"}]}`
4. Compute lowercase `HMAC-SHA256(rawBody, FIXTURE_WEBHOOK_SECRET)` and send `POST /api/webhooks/fixture/local` with `Content-Type: application/json` and `X-Fixture-Signature: sha256={digest}`. The endpoint returns `202` only after the receipt and independently recoverable item are committed.
5. Within the configured poll interval, refresh the shared inbox. Re-send the exact event to demonstrate deduplication; change both `eventId` and `messageId` for a second message in the same thread.

Operators can inspect `/api/workspaces/{workspaceId}/integrations/health` and `/integrations/failures`, then replay a quarantined item using `POST /integrations/failures/{itemId}/replay` with `{"reason":"mapping corrected"}`.
