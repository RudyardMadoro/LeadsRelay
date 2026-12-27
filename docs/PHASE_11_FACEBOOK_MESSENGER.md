# Phase 11 — Facebook Messenger integration

Messenger uses the existing Page callback and shared inbox. See [setup](FACEBOOK_MESSENGER_SETUP.md), [testing](FACEBOOK_MESSENGER_TESTING.md) and [implementation status](PHASE_11_PROGRESS.md).

## How a message reaches a representative

1. A workspace administrator authorises the app. The server exchanges a short-lived code, checks the app and granted permissions and enumerates manageable Pages. The selection grant is encrypted and bound to the actor, workspace and session. A separate Messenger connection keeps its own encrypted Page token, consent, readiness and failures. The database reserves the Page for the same workspace across Messenger and Lead Ads.
2. `FacebookWebhookService` verifies the raw signed batch using `MetaWebhookAuth` before parsing it. It splits `changes[].field=leadgen` and `entry[].messaging[]` into separate jobs. The shared receipt retains the digest and batch size. Each valid Messenger event has an encrypted recovery payload. Unroutable items retain a reason with no workspace, credentials or message body. A successful HTTP acknowledgement follows the transaction commit.
3. `IntegrationService` claims due items with a row lock. Processing rechecks the stored Page, app and workspace mapping. Delivery and read evidence goes to `MessengerDelivery`. A known Page echo reconciles an outbound send. Other Page replies are labelled as external and never create leads. The worker retries transient failures with bounded exponential backoff. Quarantined items require an enabled, matching connection, a sales management grant and a recorded replay reason.
4. `MessengerIntake` serialises each Page and PSID using the existing identity lock. The connection identifies one workspace, provider and Page. The identity and thread unique keys include that connection. Names, phone numbers, form submissions and identities on other Pages do not determine a match. An administrator with sales access can explicitly link a thread to an accessible open lead with a reason. This records both contacts in the audit history, retains the provider identity and leaves earlier message-to-lead history intact.
5. A qualifying enquiry selects the established open lead or the only open opportunity. A new customer enters the existing **New** stage and unassigned queue. The oldest active workspace service is the default. An empty catalogue gets **Inbound enquiries**. Closed or ambiguous opportunities go to the existing review queue for a deliberate link or new opportunity. A closed lead stays closed. Standalone referrals, opt-ins, opt-outs, echoes and receipts do not create opportunities.
6. The lead stores `intake_source=META`, `intake_channel=FACEBOOK_MESSENGER` and the Page ID. First-touch attribution follows the earliest customer touch by provider time. Later referrals appear on individual messages. Ad IDs, ad set and campaign fields and creative titles come from the supplied event. An ad can be attributed to Facebook Ads without a campaign name. Original referral metadata stays in the protected event.
7. Per-member read cursors and the permission-filtered unread badge notify representatives in the app. The shared lead context supplies assignment, collaborators, notes, tasks, transitions and ownership history. The inbox, private attachments and avatars use the current lead access policy. Background profile retrieval can fail without blocking capture. A missing profile uses a provisional display name.
8. Private media uses the existing attachment table and retry worker. The Messenger adapter accepts only HTTPS subdomains of `fbcdn.net` and `fbsbx.com`, rejects redirects, never sends the Page token and enforces bounded reads, media type and file signatures. The temporary download URL is encrypted and cleared on success. Unsupported or expired files remain visible as placeholders. Names are sanitised. A message can contain several attachments.

## Replies and receipts

`OutboundService` selects the adapter from the persisted connection. `OutboundStore` handles request fingerprints, durable intents, correlation, status ordering and recovery for both channels. WhatsApp templates and outbound initiation remain WhatsApp-specific.

Messenger accepts a text reply of up to 2,000 Unicode code points or a single supported file. The configured maximum is capped at 25 MiB. The attachment adapter uploads the bytes to `/{page-id}/message_attachments` and uses the attachment ID in `/{page-id}/messages`. Both calls use a versioned Graph endpoint and a server-side bearer token. The composer lists enabled MIME types from the policy response.

The standard reply window lasts 24 hours from the latest customer message or postback, or a qualifying `SHORTLINK` / `OPEN_THREAD` referral on an existing thread. New ad referrals alone, opt-ins, Page echoes, outbound activity, receipts and staff actions cannot extend it. The window is enforced at enqueue and immediately before dispatch, including after uploads and on retries. A staff opt-out or inbound stop keyword applies to the Page thread and survives relinking. An opt-in never creates an exception to the window. The implementation sends only `RESPONSE` messages.

The provider response can establish acceptance. A correlated echo establishes that a message was sent. Explicit message IDs and Page/PSID-scoped watermarks provide delivery or read evidence. Later delivery evidence cannot downgrade a read message. A lost send response or abandoned dispatch becomes `UNCERTAIN`. The worker does not resend it. A matching echo can reconcile it using the client correlation metadata. Without reliable evidence the operator must inspect the Page history.

## HTTP contract

Workspace routes below are relative to `/api/workspaces/{wid}`. All require a current session and membership. Page administration requires `WORKSPACE_ADMIN`. Customer records additionally require sales permission and record-level access.

| Method | Path | Purpose |
|---|---|---|
| POST | `/integrations/messenger/authorize` | Return a Facebook authorisation URL |
| GET | `/integrations/messenger/available` | List authorised Pages using a short-lived selection grant |
| GET, POST | `/integrations/messenger/pages` | Read Page diagnostics or connect selected `pageIds` in `SANDBOX` or `PRODUCTION` |
| POST | `/integrations/messenger/pages/{id}/verify` or `/disconnect` | Validate configuration or turn off Messenger for that Page |
| GET | `/integrations/messenger/pages/{id}/picture` | Read an available private Page image |
| GET | `/inbox`, `/inbox/unread` | List visible conversations or count unread inbound items. The list accepts `channel`, `connectionId`, `search`, `view`, `leadId`, `page` and `size` |
| GET | `/inbox/{id}`, `/inbox/{id}/avatar`, `/attachments/{id}` | Read history or protected media |
| POST | `/inbox/{id}/read` or `/link` | Advance a read cursor or explicitly link an opportunity |
| GET | `/inbox/{id}/reply-eligibility` | Return reply window, policy reasons, file types and size cap |
| POST | `/inbox/{id}/replies`, `/inbox/{id}/replies/attachment` | Queue `FREE_FORM` text or multipart `file`. Supply a stable `Idempotency-Key` |
| POST | `/inbox/{id}/messaging-preferences` | Record `OPT_OUT` or authorised `OPT_IN` evidence with scope `MESSENGER_ALL` |
| GET | `/integrations/health`, `/integrations/failures`, `/integrations/reviews` | Shared operations and matching queues |
| POST | `/integrations/failures/{id}/replay`, `/integrations/reviews/{id}/resolve` | Request replay or resolve an opportunity match |

The two app-level paths are `GET /api/integrations/messenger/callback` for the session-bound OAuth return and `GET/POST /api/webhooks/meta/facebook` for the shared Page challenge and signed deliveries. No new public inbox endpoint is exposed.

## Database changes

| Migration | Changes |
|---|---|
| V15 | Backfills Page ownership from Lead Ads, enforces shared ownership, stores expiring OAuth state and encrypted grants, and extends connection health |
| V16 | Allows channel-only contacts, adds profile and interaction fields, recipient and external reply metadata, private media retrieval references and unique attachment parts |
| V17 | Adds outbound Page and recipient snapshots, scoped messaging preferences, status recipient IDs and monotonic receipt watermarks |

The existing V7 identity, conversation, provider message and webhook keys remain active. No existing data needs to be deleted. Deploy the application and migrations together because the attachment insert now uses a composite conflict key.
