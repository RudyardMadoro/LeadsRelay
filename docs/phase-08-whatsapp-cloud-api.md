# Phase 8 WhatsApp Cloud API setup

Phase 8 uses the existing durable Phase 7 receipt, item, worker, retry, quarantine and replay path. It adds the official WhatsApp Business Account webhook shape for inbound messages and status events only. Outbound replies, templates and other Meta channels remain out of scope.

The connector is pinned to Graph API `v27.0`, as selected in Phase 1. Recheck the [Meta version schedule](https://developers.facebook.com/docs/graph-api/changelog/versions) and WhatsApp changelog before changing `META_API_VERSION`.

## Server configuration

Set these values in the deployment secret/configuration service. Do not commit or print their real values.

| Name | Purpose |
|---|---|
| `META_APP_ID` | Meta app used for token/app validation and the WABA subscription. |
| `META_APP_SECRET` | App secret used for `X-Hub-Signature-256` validation and token debugging. |
| `META_WEBHOOK_VERIFY_TOKEN` | An independent random value entered in the Meta callback configuration. |
| `META_APP_ENVIRONMENT` | Server-side label for this Meta app deployment, such as `pilot-test` or `production`. |
| `META_API_VERSION` | Graph API version; defaults to the pinned `v27.0`. |
| `CREDENTIAL_ENCRYPTION_KEY` | Long random deployment secret used to encrypt workspace access tokens at rest. Rotation requires a controlled reconnect of affected connections. |
| `META_MEDIA_MAX_BYTES` | Maximum accepted inbound media size; defaults to 25 MiB. |
| `META_MEDIA_MAX_ATTEMPTS` | Bounded media retrieval attempts; defaults to 5. |

`META_BASE_URL` exists only to support controlled integration tests and defaults to `https://graph.facebook.com`. Do not point production at an untrusted host.

The WABA access token is entered by a workspace administrator through Connections. It is sent only to the backend, encrypted before storage, never returned by an API, and redacted from health and audit data. Use a supported long-lived/system-user token lifecycle owned by the pilot's app operations owner.

## Prepare an existing authorised test asset

Phase 8 follows the Phase 1 direct-business pilot approach; it does not require or implement embedded signup.

1. In the correct Meta business portfolio, confirm the app, test WABA and receiving phone number ID are owned or assigned to the named pilot operator.
2. Grant the token the least-privilege WhatsApp permissions used by the connector: `whatsapp_business_messaging` and `whatsapp_business_management`.
3. Add the intended customer phone as an authorised test recipient when using Meta's test number.
4. Configure the WhatsApp Business Account webhook callback as `https://{public-host}/api/webhooks/meta/whatsapp`, enter the exact `META_WEBHOOK_VERIFY_TOKEN`, and subscribe the app/WABA to the `messages` field. Meta sends message and outbound status notifications through that field.
5. In LeadsRelay, open **Shared inbox → Connections**, enter the WABA ID, receiving phone number ID, environment and access token, then select **Verify and connect existing asset**.

The backend reads the WABA phone-number collection, verifies that the phone number ID belongs to that WABA, checks that the token belongs to `META_APP_ID` with both required scopes, subscribes the app to the WABA, and reads the subscription back. Only then does it enable routing. A receiving phone number can have one active workspace mapping.

Connection health displays the verified business display number, WABA and phone-number IDs, environment, pinned API version, verification/subscription state, separate test and production readiness, last receipt, last successfully processed item, last inbound customer message and a redacted actionable error. Selecting Production and recording approval evidence is separate from successful test verification.

## Callback and processing behaviour

- Callback verification checks `hub.mode`, `hub.challenge` and `hub.verify_token`.
- Deliveries validate `X-Hub-Signature-256` against the exact request bytes before JSON parsing.
- A valid delivery is acknowledged with `200` only after the raw recovery receipt and independently processable message/status items commit.
- Routing uses the verified pair `entry.id` (WABA ID) and `value.metadata.phone_number_id` (receiving number ID). The customer number, request-supplied workspace values and default workspaces are never routing inputs.
- Unknown, disabled and WABA-mismatched receiving assets are quarantined before contact, conversation, lead or message creation.
- Media is retrieved asynchronously by media ID with the encrypted connection credential. Each retry requests a fresh temporary URL. Failed media stays visible as a retained message placeholder.

Meta's generic webhook verification and signature contract is documented in [Getting Started — Webhooks](https://developers.facebook.com/docs/graph-api/webhooks/getting-started/). The platform overview is [WhatsApp Business Platform](https://developers.facebook.com/documentation/business-messaging/whatsapp/overview/).

## Manual customer-phone test

1. Confirm the connection shows **Verified**, **subscription verified** and **test ready**. Production readiness may remain false for a test asset.
2. From the authorised customer/test phone, open the click-to-WhatsApp ad or test referral and send a unique enquiry.
3. Wait for the worker poll interval, then refresh **Shared inbox → Team**. Confirm one conversation shows the receiving business number, customer, message time, WhatsApp channel and supplied referral. Confirm one contact and one unassigned New lead were created when the sender had no confirmed match.
4. Send a second organic message. Confirm it appears once in the same thread and that the original first-touch referral remains.
5. Send an image or document. Confirm the message appears immediately in a pending state and later offers an authorised download. Temporarily block Graph access to verify that a placeholder remains and a later retry does not create another message.
6. Assign the lead to Rep A, transfer it to Rep B without retaining Rep A, and confirm Rep B can open the retained thread/media while Rep A's direct thread and attachment requests are denied.
7. Record redacted evidence containing environment, asset ID suffixes, provider message ID suffix, observed inbox timestamp and result. Never store a token, full customer number, message body or media in the evidence.

## Fixture versus live evidence

The provider-shaped JSON under `backend/src/test/resources/meta/` is sanitised simulated webhook evidence. It exercises signatures, WABA/phone routing, referral attribution, concurrency, deduplication, replay, mixed messages/statuses, media retry and manager reconciliation without contacting Meta.

A live check is verified only when a real authorised customer/test phone sends a message through the configured Meta WABA and the corresponding provider message reaches the correct LeadsRelay workspace through the public callback. No live Meta asset or credential is included in this repository.
