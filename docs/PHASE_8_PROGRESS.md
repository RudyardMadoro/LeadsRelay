# Phase 8 progress — WhatsApp inbound capture

Implemented on 11 December 2026 (Africa/Johannesburg).

## Delivered

- Official WhatsApp Cloud API callback verification and `X-Hub-Signature-256` validation over original request bytes, with independently durable `entry`/`change` message and status items in the existing Phase 7 worker.
- Server-side WABA plus receiving phone-number routing, conflict prevention, encrypted workspace credentials, permission/relationship/subscription verification, reconnect, redacted health, and distinct test/production readiness.
- Asset-scoped verified sender identities, concurrency-safe first contact/thread/lead creation, retained single conversation history, message-level opportunity links, weak-match review, closed-opportunity protection and unassigned intake fallback.
- Text, image, audio/voice, video, document and sticker metadata; reply context; unsupported placeholders; asynchronous private media retrieval with type/size checks, fresh-URL retry and access rechecks.
- Click-to-WhatsApp referral touches and immutable first-touch attribution, with absent campaign/ad fields left unknown.
- Manager Needs review workflow with candidate service, stage, owner and activity context; atomic link/create resolution; recorded actor/time/reason/outcome; replay-safe provider identities.
- Shared inbox UI for receiving number, sender, content/media state and referral; connection settings/health; and manager review.

## Migration

Flyway `V8__create_whatsapp_inbound_capture.sql` extends connections, channel identities, conversations, messages and leads; adds private attachments and inbound review items; and creates the single-active receiving-number constraint and worker indexes.

## Configuration

The runtime now expects `META_APP_ID`, `META_APP_SECRET`, `META_WEBHOOK_VERIFY_TOKEN`, `META_APP_ENVIRONMENT`, `META_API_VERSION`, `CREDENTIAL_ENCRYPTION_KEY`, `META_MEDIA_MAX_BYTES` and `META_MEDIA_MAX_ATTEMPTS`. Workspace access tokens remain server-side and are encrypted at rest. The callback/subscription and Meta test-asset procedure is documented in `docs/phase-08-whatsapp-cloud-api.md`.

## Checks run

- `backend\mvnw.cmd --batch-mode clean verify`: **passed**, 25 tests, 0 failures/errors/skips. Every test database migrated from empty through Flyway V8.
- `frontend\npm run lint`: **passed**.
- `frontend\npm test -- --watch=false --browsers=ChromeHeadless`: **passed**, 3 tests.
- `frontend\npm run build`: **passed**, production bundle generated.

## Verification state

Sanitised provider-shaped fixtures verify the simulated callback path. They are not proof of a live Meta delivery. The exact remaining live check is: configure a real authorised WABA/phone in the Connections view, complete public callback verification/subscription, send one inbound message from an authorised customer/test phone, and record that its real provider message ID appeared once in the correct workspace inbox. Live Meta assets were unavailable during implementation, so this remains **Pending verification**.
