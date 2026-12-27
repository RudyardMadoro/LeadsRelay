# Connect Facebook Pages to LeadsRelay

Use a development app or a controlled test Page first. This guide assumes one existing Meta app, one HTTPS origin serving Angular and forwarding `/api` to Spring, and an active workspace administrator. Keep live credentials in your deployment secret store. The example host `relay.example.org` is a placeholder.

## Prepare the app and Page

1. Open the existing app in [Meta for Developers](https://developers.facebook.com/apps/). Confirm the app ID, business owner, app mode and existing Lead Ads webhook configuration. Leave the `leadgen` field enabled if the app receives Instant Forms. LeadsRelay defaults to [Graph API v27.0](https://developers.facebook.com/docs/graph-api/changelog/). Keep the app and backend version aligned.
2. Enable the Messenger Platform use case and Facebook Login for the app. If you use Facebook Login for Business, create a configuration for these Pages and put its ID in `MESSENGER_LOGIN_CONFIG_ID`. Leaving it empty uses an explicit scope list in the authorisation URL. Follow Meta's [Messenger quick start](https://developers.facebook.com/docs/messenger-platform/getting-started/quick-start/).
3. Give the connecting Facebook user access to the test Pages and assign the user an app role for development. Confirm the user can message as the Page and manage its subscriptions. The server checks the Page tasks returned by [User accounts](https://developers.facebook.com/docs/graph-api/reference/user/accounts/) and verifies the selected Page using its own token.
4. Grant `pages_show_list` for Page discovery, `pages_manage_metadata` for webhook subscriptions and `pages_messaging` for messaging. A Lead Ads grant alone is insufficient. The client requests a Page picture only when `pages_read_engagement` is already available. It does not require this optional permission for the basic flow. Review the [Page subscription requirements](https://developers.facebook.com/docs/graph-api/reference/page/subscribed_apps/) and [Page picture reference](https://developers.facebook.com/docs/graph-api/reference/page/picture/).

## Configure LeadsRelay and Meta

5. Add `https://relay.example.org/api/integrations/messenger/callback` to the valid OAuth redirect URIs. Set `MESSENGER_REDIRECT_URI` to that exact URL and `ALLOWED_ORIGIN` to `https://relay.example.org`. Open LeadsRelay on that same public origin to sign in. OAuth requires the same session cookie on the return trip. For development, a private HTTPS development proxy can forward the UI and API. Only expose the required routes. Do not expose bootstrap, actuator or database services publicly.
6. Configure the app's **Page** webhook callback as `https://relay.example.org/api/webhooks/meta/facebook`. Verification checks that exact callback on the OAuth redirect origin. Messenger and Lead Ads share this address. WhatsApp continues to use `/api/webhooks/meta/whatsapp`.
7. Choose a high-entropy webhook verification token. Inject the same value in Meta and `META_WEBHOOK_VERIFY_TOKEN`, configure the app secret and restart the backend before verifying. The GET challenge uses the verification token. POST signatures use `META_APP_SECRET` over unmodified request bytes. Avoid logging request bodies, OAuth query parameters, verification tokens or authorisation headers.
8. Activate the Page webhook fields `messages`, `messaging_postbacks`, `messaging_referrals`, `message_deliveries`, `message_reads` and `message_echoes`. Enable `messaging_optins` and `messaging_optouts` where available. The server checks the app subscription, unions enabled Messenger fields with existing Page fields and reads back the result. See Meta's [app subscriptions](https://developers.facebook.com/docs/graph-api/reference/app/subscriptions/), [webhooks for Pages](https://developers.facebook.com/docs/graph-api/webhooks/getting-started/webhooks-for-pages) and [Page subscribed apps](https://developers.facebook.com/docs/graph-api/reference/page/subscribed_apps/).

| Environment setting | How to set it |
|---|---|
| `META_APP_ID`, `META_APP_SECRET`, `META_WEBHOOK_VERIFY_TOKEN` | Inject server-side values for this app. Never use the app secret as the verification token |
| `META_APP_ENVIRONMENT`, `META_API_VERSION` | Use a stable environment name such as `primary` and `v27.0`. Changing them requires checking existing connections |
| `CREDENTIAL_ENCRYPTION_KEY` | Generate a private random value of at least 32 characters. Keep it stable and backed up securely. Existing encrypted credentials and events depend on it |
| `ALLOWED_ORIGIN`, `SESSION_COOKIE_SECURE` | Use the public HTTPS origin and `true` for TLS |
| `MESSENGER_REDIRECT_URI`, `MESSENGER_LOGIN_CONFIG_ID` | Exact HTTPS return URL and optional Login for Business configuration ID |
| `MESSENGER_PRODUCTION_APPROVED` | Leave `false` until operator review and external approvals are complete |
| `MESSENGER_ATTACHMENTS_ENABLED` | `true` by default. Set `false` to disable Messenger attachment replies |
| `META_MEDIA_MAX_BYTES`, `META_MEDIA_MAX_ATTEMPTS` | Default 26214400 bytes and 5 retrieval attempts. Smaller operator limits apply. Messenger caps files at 25 MiB |
| `WEBHOOK_WORKER_ENABLED`, `WEBHOOK_POLL_MS`, `WEBHOOK_MAX_ATTEMPTS` | Defaults are `true`, 2000 ms and 5 attempts. The worker also drives media and outbound dispatch |
| `OUTBOUND_DISPATCH_ENABLED`, `OUTBOUND_MAX_ATTEMPTS` | Dispatch defaults to `false`. Enable only on an isolated, authorised pilot or approved deployment. This switch also affects WhatsApp. Default retry limit is 5 |

Keep `META_BASE_URL` at the Graph default for real assets. The loopback endpoint override is for local mock tests. `FACEBOOK_PAGE_CREDENTIALS` belongs to Lead Ads. Messenger obtains its own credentials through OAuth. The Sandbox label records operator intent and still uses the configured Graph endpoint. It does not simulate traffic or block real sends on its own.

## Connect and check

9. In **Settings → Integrations → Facebook Messenger**, choose **Authorise with Facebook**. Grant the requested Page access and return within ten minutes. Select one or more Pages, choose **Sandbox** and click **Verify and connect** within the next ten minutes. Verify the Page name, granted scopes, subscriptions, actor, validation time and readiness. **Reauthorise** repeats the flow for the same Page. **Disconnect** clears the local Messenger credential and routing, leaving history, Page ownership and the shared remote app subscription intact. Remove remote fields in Meta only after checking other consumers.
10. From an authorised test account, send a fresh message to the Page. In the shared inbox filter by Messenger, then by the receiving Page. Confirm a New lead, Page attribution, readable text and unread badge. Claim or assign the lead before replying. Sales data access is separately permissioned.
11. On an isolated pilot, enable the shared dispatch switch and restart the backend. Use an authorised rep to reply inside the [standard 24-hour window](https://developers.facebook.com/docs/messenger-platform/send-messages/). Verify the correct Page and thread at the recipient. Inspect acceptance, echo and available delivery/read evidence. Test a supported image. Pause dispatch after the pilot if it was previously off.
12. Use an authorised `m.me` link with a unique test reference or a Click-to-Messenger test ad. Send a customer message and inspect first-touch and message referral fields. Only provider-supplied campaign details appear. Follow the [two-Page test](FACEBOOK_MESSENGER_TESTING.md) before approving a rollout.

## Troubleshoot and release

13. Use **Verify**, **Webhook activity** and the Page counters to diagnose a failure.

| Symptom | Recovery |
|---|---|
| Invalid or expired return | Sign in on the redirect origin and restart authorisation in a single tab. Check the exact URI and session expiry |
| Page missing or permission denied | Check Page tasks, app role, granular grant and login configuration. Reauthorise the specific Pages |
| Subscription incomplete | Verify the active Page callback and six fields at app level, then reconnect to repair missing Page subscriptions |
| Page belongs to another workspace | Check ownership with the administrator. Disabling a capability retains its historical reservation |
| Callback verification fails | Check the verify token and unmodified callback body. Confirm the app secret and app environment |
| Enquiries absent | Check worker health, Page ID, subscription and quarantine counts. A manager can replay a routed failed event with a reason after fixing the cause. Unowned deliveries cannot be assigned manually |
| Waiting, expired or opted out | Check access, assignment and the latest customer interaction. Respect opt-outs. Wait for a qualifying customer action and any required consent |
| Rate limited or uncertain | Honour the provider delay. For uncertain replies inspect Page history and correlation before considering any further send |
| Missing image or file | Check file size, MIME type and CDN reachability. Expired or unsupported files require a fresh supported copy |

14. For production, document the asset owner, requested scopes and concrete app use case. Complete the business verification and any technology-provider checks Meta requires for your app. Supply the privacy policy, data deletion instructions, reviewer test access and a recording of discovery, opt-in, inbound capture, reply restrictions and disconnection. Submit the relevant permissions and features for [App Review](https://developers.facebook.com/docs/app-review/) and obtain Advanced Access where required for external businesses and people without app roles. Confirm Live mode and record the approval evidence outside the repository. Then set `MESSENGER_PRODUCTION_APPROVED=true` and explicitly authorise the Page as **Production**. A development-mode pass or the flag alone cannot demonstrate approval. Repeat the controlled delivery, isolation and rollback checks with the approved assets.
