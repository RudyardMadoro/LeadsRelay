# Phase 12 — Instagram professional messaging

[Setup and access](INSTAGRAM_SETUP_GUIDE.md) · [Tests and pilot checklist](PHASE_12_TESTING.md) · [Product requirements](LeadsRelay_Requirements_v1.0.md)

A customer can message a connected professional account and continue the same conversation with a new representative after a transfer. Staff use the existing inbox, opportunity, notes, task and assignment screens. Instagram Direct is distinct from an Instant Form submitted on an Instagram placement.

## Assessment and design

The repository uses Spring Boot, Java 21, JDBC, PostgreSQL, Flyway and a standalone Angular Mantis UI. Phases 7–11 already supplied raw-body Meta verification, durable jobs, encrypted credentials, scoped identities, review, private files, per-member read cursors and a durable outbox. The missing pieces were Instagram account discovery, proof of the linked Page, Instagram event parsing, content changes and the channel policy. No separate conversation, message, contact or send store was added.

| Requirement | Implementation |
|---|---|
| META-04 | Administrator-selected accounts, verified Instagram routing, media and attribution, unsupported event diagnostics |
| INT-04 | Customer interaction clock, thread opt-out, credential and role checks at enqueue and dispatch |
| LEAD-04 | Authorised history and media, placeholders, quoted replies and evidence-based send states |
| AT-04 | Separate Page and Instagram routes, account-scoped tests and the live pilot in the testing guide |

The chosen approach is **Instagram API with Facebook Login**. It uses the existing versioned Facebook Graph host, app, linked Page credentials and Page subscription model. Both Business and Creator accounts must be linked to eligible Pages. [Instagram Login](https://developers.facebook.com/docs/instagram-platform/instagram-api-with-instagram-login/) also supports professional accounts without Pages, but uses a different host, tokens and scopes. This implementation accepts only the [Facebook Login flow](https://developers.facebook.com/docs/instagram-platform/instagram-api-with-facebook-login/). A workspace can authorise Instagram without enabling Messenger or Lead Ads.

## Storage and isolation

Flyway `V18__instagram_professional_messaging.sql` extends V1–V17 in place. It adds account metadata, an Instagram uniqueness index across environments, a linked Page ownership trigger using `facebook_page_owner`, and `instagram_authorization` for short-lived, session-bound grants. Disconnect clears local credentials and stops routing. The connection and ownership reservation remain with the original workspace, as does history.

The unique connection and participant key identifies an Instagram-scoped ID (IGSID) in precisely one professional account. It is never a phone, PSID, ad ID or username. The existing external thread key uses this scoped participant and retains a supplied provider conversation ID separately. Profile and manual usernames live on different records. A typed handle can be the only contact detail during manual intake, but creates no verified identity or outbound route.

V18 also adds message content state, reaction, edit time and reference, provider attachment ID and expiry, a linked Page snapshot on `outbound_send`, and the thread-specific `INSTAGRAM_ALL` preference. `instagram_message_update` is a compact pending-change record keyed by connection, participant and provider message ID. It allows changes before the original message or send acknowledgment without creating a lead. Changes keep provider ordering and deletion wins. Unsent messages retain a timestamp and placeholder. Their attachments are removed, content and references suppressed, and linked send text redacted. Instagram lead summaries deliberately omit the private body to avoid a stale copy after unsend.

## Inbound processing

1. The app challenge uses `MetaWebhookAuth`. The POST handler enforces a 2 MiB batch limit and verifies `X-Hub-Signature-256` over the original bytes before parsing `object=instagram`. Only signed items from the app environment, app ID, enabled subscribed account and matching participants can enter processing.
2. `InstagramWebhookService` splits all entries and messaging elements. It also accepts the corresponding Instagram field/value envelopes. A receipt stores the digest and count. A valid item stores an encrypted recovery payload with ephemeral story and shared content URLs removed. The success response follows the database commit. Invalid siblings are quarantined separately. Unknown accounts have no workspace, payload or replay route.
3. `IntegrationService` claims due items under row locks, rechecks routing and serialises work for each connection and IGSID using the existing identity lock. Provider message IDs deduplicate messages within the account. Changes use distinct event keys. Retryable failures back off to the configured limit. Quarantine and audited replay retain the same account binding. Completed Instagram items discard the recovery payload.
4. Shared direct-message intake finds a verified identity or creates a channel-only contact with a provisional label. The profile worker requests name, username and profile picture when accessible. Denied profile access leaves the message usable. A known linked open opportunity takes priority, followed by the only open opportunity. New customers enter the normal unassigned queue at New, using the oldest active service or Inbound enquiries. Ambiguity and closed history go to review. Explicit cross-contact linking requires an administrator with sales access, a reason and the expected previous link. It preserves prior message-to-lead history.
5. Customer DMs and postbacks can create opportunities. Standalone referrals and external replies may establish context without creating leads. Reads, reactions, changes and unsupported operational events never create leads. The earliest customer touch by provider time determines initial attribution. Later ad, creative, story, reference, campaign and ad set information stays on the individual messages when supplied. A new DM alone does not imply a paid campaign. No ad lookup or ad management permission is required.
6. The shared read cursor, permission-filtered unread badge and polling refresh the list and thread. Existing assignment access controls notes, tasks, history, avatar and private file retrieval after handover. Activity uses existing lead creation, message, linking, transfer and outbound status events.

## Content and media

| Provider evidence | Handling |
|---|---|
| Text, emoji, quick reply, postback, reply reference | Customer bubble with available text and context |
| Image, video, audio or voice clip, file, supported sticker | Bounded private retrieval when an allowed CDN URL is available. The inbox previews browser-supported images, audio and video |
| `ig_post`, `ig_reel`, `reel`, legacy `share`, story reply or mention | Preserve text and supplied references. Do not fetch pages or archive ephemeral story or shared post media. Paired legacy and current post attachments are counted once |
| `message_edit`, `reaction`, `read.mid`, `message.is_deleted`, `message.is_echo` | Update the target, reconcile the corresponding send or show an external reply |
| Unsupported message or missing content | Visible placeholder. Operational events outside the supported set stay in diagnostics |

The worker permits HTTPS on approved Meta CDN subdomains and a restricted Instagram lookaside path. It rejects credentials in URLs, redirects, nonstandard ports, oversized files, disallowed MIME types and invalid file signatures. It sends no Page credential to the CDN. Temporary URLs are encrypted and cleared at completion. HTTP 410 or supplied expiry can establish expiration. Other failures use a general unavailable or retrieval-failed state. Transient retrieval retries are bounded. There is no manual retry for permanently missing files. Every retrieval rechecks workspace and conversation access and returns private bytes with no-store and nosniff headers.

## Sending and recovery

The UI opens existing Instagram conversations from the lead, contact or inbox. The server derives the business asset, linked Page and IGSID from the persisted thread. The request cannot choose a recipient, username or account. Quoting resolves a local message UUID within the same thread. Templates and cold initiation remain unavailable.

The local policy is deliberately conservative. It permits a reply strictly before 24 hours from the latest qualifying customer DM or postback, using provider occurrence time. Future timestamps do not open a window. Reads, reactions, standalone referrals, edits, echoes, staff messages, receipt times and replay do not extend it. The product does not invoke ad-origin extensions, tags or human-agent exceptions. See the [Instagram messaging changelog](https://developers.facebook.com/documentation/business-messaging/instagram-messaging/changelog).

The policy checks active membership, visibility, lead access, a linked open opportunity, verified identity, account, permissions, expiry, opt-out and the operator dispatch switch. A queued attempt rechecks the snapshots, queries current Page linkage at Meta, and re-evaluates policy immediately before sending, including after upload. Account changes, credential changes, handover or window expiry can block an earlier queued intent.

- Text must be nonblank, under 1,000 Unicode code points and at most 1,000 UTF-8 bytes.
- One supported attachment per reply is accepted. JPEG, PNG and GIF are capped at 8,000,000 bytes. MP4 video, MP4/M4A or WAV audio and PDF are capped at 25,000,000 bytes. The configured media ceiling can lower these caps. Upload uses the Page attachment edge and `platform=instagram`. The Send API uses the resulting attachment ID. The optional grants and channel flag must permit uploads.
- The durable request key and fingerprint prevent duplicated submission. Queue, dispatch and acceptance are separate from confirmed sent or read evidence. A provider message ID is not proof of delivery. The app does not manufacture a delivery status. Exact message ID, account and IGSID evidence reconciles early reads and echoes. Native replies remain external.
- Confirmed throttling or preparation failures can retry with backoff. A lost send response, ambiguous provider failure or abandoned dispatch becomes `UNCERTAIN` and cannot be automatically resent. If Meta supplies no correlatable ID, check native history manually. Similar text is insufficient evidence.

## HTTP contract

The public challenge and signed batch use `GET` and `POST /api/webhooks/meta/instagram`. The OAuth browser return is `GET /api/integrations/instagram/callback`. It consumes a single-use, ten-minute state bound to the initiating session, user and workspace and redirects to `/integrations/instagram` on the configured origin. Only a result code is returned to the UI.

Workspace paths below start with `/api/workspaces/{wid}`. All require active membership.

| Method | Path | Purpose |
|---|---|---|
| POST | `/integrations/instagram/authorize` | Administrator starts OAuth |
| GET | `/integrations/instagram/available` | Discover eligible accounts with a temporary grant |
| GET, POST | `/integrations/instagram/accounts` | Account health or connect selected `accountIds` with `environment` set to `SANDBOX` or `PRODUCTION` |
| POST | `/integrations/instagram/accounts/{id}/verify` or `/disconnect` on that account | Check access or disable locally |
| GET | `/integrations/instagram/accounts/{id}/picture` | Protected business avatar |
| GET | `/inbox`, `/inbox/unread`, `/inbox/{id}` | List, badge and history. List accepts `channel=INSTAGRAM`, `connectionId`, `leadId`, `contactId`, `search`, `view`, `page` and `size` |
| GET | `/inbox/{id}/avatar`, `/attachments/{id}` | Current viewer authorised media |
| POST | `/inbox/{id}/read`, `/inbox/{id}/link` | Update cursor or explicitly link a lead |
| GET | `/inbox/{id}/reply-eligibility` | Restrictions, file types, size and expiry |
| POST | `/inbox/{id}/replies`, `/inbox/{id}/replies/attachment` | `FREE_FORM` text or multipart `file`, stable `Idempotency-Key` and optional `replyToMessageId` |
| POST | `/inbox/{id}/messaging-preferences` | Record opt-out or authorised reconsent evidence for `INSTAGRAM_ALL` |
| POST | `/leads` | Optional unverified `contact.instagramUsername` during manual capture |
| GET | `/integrations/health`, `/integrations/failures`, `/integrations/reviews` | Operational counts, sanitised failure reasons and review queue |
| POST | `/integrations/failures/{id}/replay`, `/integrations/reviews/{id}/resolve` | Audited recovery or opportunity decision |

The account endpoints require `WORKSPACE_ADMIN`. Shared operations require `MANAGE_SALES` and Instagram replay also requires the administrator role. Sales data requires `VIEW_SALES_DATA` plus record visibility. Access tokens, encrypted grants, raw payloads and signed media URLs are excluded from the HTTP projections.

## Verification and limitations

[Phase 12 testing](PHASE_12_TESTING.md) records the actual test runs, acceptance cases and remaining production gates. Tests exercise PostgreSQL, local HTTP adapters and synthetic provider events. Device delivery, real app permissions, exact field availability, public HTTPS reachability and production approval still require the authorised pilot. The existing cookie and CSRF configuration, encryption-key lifecycle, log redaction and media retention require deployment review before public exposure.
