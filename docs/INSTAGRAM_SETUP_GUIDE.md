# Instagram setup guide

This guide is for **Instagram API with Facebook Login**. A Page-linked professional account and an authorised Meta tester are required for a live pilot. No Meta credentials are required to run the automated suites. [Architecture and endpoints](PHASE_12_INSTAGRAM_MESSAGING.md) · [Acceptance scenarios](PHASE_12_TESTING.md)

## 1. Select a Meta app

Use the same Meta app as the existing Facebook integrations for this deployment. In [Meta for Developers](https://developers.facebook.com/apps/), select the business app or create one with the business messaging use case. Keep development and production credentials in separate deployment environments. Record the app ID, app owner and approved test assets. Store secrets in your deployment secret manager.

## 2. Prepare an eligible account

Use an Instagram Business or Creator account. A consumer account is ineligible. Allow connected tools to access messages in the Instagram account's message controls. Use a consenting tester and a dedicated business inbox. Do not use a real customer for a pilot.

## 3. Link the Facebook Page

In Meta Business Suite or Page settings, confirm the intended Page and professional Instagram account are linked. The person authorising LeadsRelay must have a Page messaging task and a management, creation, moderation or full-control task. The connector discovers manageable Pages using `/me/accounts` and the `instagram_business_account` relationship. Direct Page access is the supported setup. A missing edge, insufficient task access or an inaccessible asset excludes the account. No advertising permissions are requested to work around missing access.

## 4. Configure the correct API

Enable Instagram messaging through the [Messenger Platform for Instagram](https://developers.facebook.com/documentation/business-messaging/instagram-messaging/) and Facebook Login for the app. Use `graph.facebook.com` and `META_API_VERSION=v27.0`, the repository's configurable version. Before a version change, check [Meta platform versioning](https://developers.facebook.com/docs/graph-api/guides/versioning/) and the [Instagram changelog](https://developers.facebook.com/documentation/business-messaging/instagram-messaging/changelog) against all four Meta integrations.

Do not enter Instagram Login credentials or its `instagram_business_*` scopes. This integration exchanges a Facebook user grant and obtains a separate Page credential for each selected account. It does not require a LeadsRelay Messenger connection.

## 5. Register the browser return

For an example public origin of `https://pilot.example.org`, register the exact valid OAuth redirect URI `https://pilot.example.org/api/integrations/instagram/callback`. Set `INSTAGRAM_REDIRECT_URI` to the identical URL, with no query, fragment or trailing slash. Serve the application and API through the same trusted HTTPS origin so the session cookie accompanies the return. `ALLOWED_ORIGIN` determines the UI redirect to `/integrations/instagram`. A configured Facebook Login for Business flow can supply `INSTAGRAM_LOGIN_CONFIG_ID`. Its configured grants must include the required permissions. With no config ID, the app sends an explicit scope list.

State is random, single-use, valid for ten minutes and bound to the session, user and workspace. Return in the same browser session. The server exchanges the code, exchanges the short-lived user token for a long-lived grant and checks the issuing app and permissions. The encrypted selection grant lasts ten minutes and is consumed on successful connection. Only the encrypted Page credential remains on a connection. The connector uses the earlier positive token or data-access expiry when available. An absent expiry does not guarantee permanent access. Role changes, revocation, asset relinking or key rotation can require reauthorisation. See [Meta access tokens](https://developers.facebook.com/docs/facebook-login/guides/access-tokens/) and [Page access tokens](https://developers.facebook.com/docs/pages-api/getting-started/).

## 6. Configure permissions

| Grant | Use |
|---|---|
| `pages_show_list` | Discover authorised Pages |
| `pages_read_engagement` | Read linked Page and professional account information |
| `pages_manage_metadata` | Check and install Page webhook subscriptions |
| `instagram_basic` | Identify the linked professional account |
| `instagram_manage_messages` | Instagram inbox and replies |
| `instagram_manage_comments`, `pages_messaging` | Additional grants for [uploading media](https://developers.facebook.com/documentation/business-messaging/instagram-messaging/features/attachment-upload) when enabled |

Use only the selected test assets at consent. An incomplete core grant blocks connection. Optional upload grants can be declined without enabling uploads on that connection. Set `INSTAGRAM_ATTACHMENTS_ENABLED=false` for a text-only outbound pilot, then authorise again. This does not turn off protection or ingestion of inbound media.

## 7. Register the public callback

In Webhooks, choose the **Instagram** object. Set the callback to `https://pilot.example.org/api/webhooks/meta/instagram` and enter the independent `META_WEBHOOK_VERIFY_TOKEN`. GET with `hub.mode=subscribe`, `hub.verify_token` and `hub.challenge` must return the challenge as plain text. POST requires Meta's `X-Hub-Signature-256` generated with the app secret. Preserve the raw body and header at the proxy. Do not point Instagram at the Page or WhatsApp callback. Suppress request bodies, query strings and authorisation headers from proxy and diagnostic logs.

## 8. Subscribe to the fields

Configure the fields exposed for this app and Graph version in the [Instagram webhook reference](https://developers.facebook.com/docs/graph-api/webhooks/reference/instagram/).

| Field | Evidence |
|---|---|
| `messages` | Required. Messages, attachments, replies, echoes, unsupported content and unsend evidence |
| `messaging_postbacks` | Button selections |
| `messaging_referral` | Referral context, also checked inside messages and postbacks |
| `messaging_seen` | Read evidence for a message ID |
| `message_reactions` | React or unreact |
| `message_edit` | Changes to message text |

The app dashboard manages Instagram fields. Follow [Meta's Page installation requirements](https://developers.facebook.com/docs/graph-api/webhooks/getting-started/webhooks-for-instagram/). LeadsRelay checks the app subscription when visible, including the callback address and `messages`. When Graph omits the Instagram object, confirm its fields in the dashboard and verify with an actual DM. Independently, the connector checks `/{page-id}/subscribed_apps` with the Page token, retaining existing subscriptions. If none exist it installs the Page `name` field and checks again. A Page subscription alone is insufficient evidence of Instagram delivery. Check conversation routing if another app controls the thread.

## 9. Configure local development

Follow the [README](../README.md) to start PostgreSQL, import the local environment, run Spring Boot and start Angular. Use an authorised HTTPS tunnel or reverse proxy for a live callback. Serve Angular routes and forward `/api` to Spring. Keep the tunnel host stable and use that origin to log in. Do not expose Actuator, database ports or fixture endpoints publicly.

| Environment variable | Value or instruction |
|---|---|
| `META_APP_ID`, `META_APP_SECRET`, `META_WEBHOOK_VERIFY_TOKEN` | App identifier and two distinct private values |
| `META_APP_ENVIRONMENT` | Stable deployment label, default `primary` |
| `META_API_VERSION` | `v27.0` |
| `CREDENTIAL_ENCRYPTION_KEY` | A stable private random value of at least 32 characters, never the local sample |
| `INSTAGRAM_REDIRECT_URI` | The exact HTTPS callback from step 5 |
| `INSTAGRAM_LOGIN_CONFIG_ID` | Optional configured Facebook Login for Business ID |
| `INSTAGRAM_PRODUCTION_APPROVED` | `false` until production review is complete |
| `INSTAGRAM_ATTACHMENTS_ENABLED` | `true` by default. Disable to omit optional upload scopes |
| `ALLOWED_ORIGIN`, `SESSION_COOKIE_SECURE` | Public pilot origin and `true` for HTTPS |
| `WEBHOOK_WORKER_ENABLED`, `WEBHOOK_POLL_MS`, `WEBHOOK_MAX_ATTEMPTS` | Defaults `true`, `2000`, `5` |
| `META_MEDIA_MAX_BYTES`, `META_MEDIA_MAX_ATTEMPTS` | Defaults `26214400` and `5`. Provider limits can be smaller |
| `OUTBOUND_DISPATCH_ENABLED`, `OUTBOUND_MAX_ATTEMPTS` | Defaults `false` and `5`. The switch affects **WhatsApp, Messenger and Instagram** |

Keep dispatch off during setup. Inspect all pending sends and use an isolated test database before enabling it. Never enable it on the demo seed or a database containing real recipients without explicit authorisation. Restart Spring after changing environment variables. Verify health and the V18 migration locally. No separate webhook platform, public attachment bucket or additional database is needed.

## 10. Connect, verify or disconnect

1. Sign in as a workspace administrator and open **Integrations → Instagram**. Sales access is separate. Use a member with `VIEW_SALES_DATA` for the inbox and `MANAGE_SALES` for failure and review operations.
2. Select **Authorise with Facebook**, sign in and approve the intended grants and test assets. Select one or more discovered accounts, choose **Sandbox**, and choose **Verify and connect**. Sandbox is a local readiness label. Calls still go to Meta.
3. Check the professional account ID, username, linked Page ID, expiry, granted permissions and callback fields. Use **Test connection** to revalidate. Reauthorisation repeats the browser flow and updates the existing account in place.
4. **Disconnect** stops new routing and sends, clears the local Page credential and preserves authorised history. It does not remove the shared Page subscription or transfer ownership to another workspace. Review external permissions separately if the whole app should be revoked.

## 11. Verify inbound capture

Have the authorised test customer send a unique DM. Check **Last webhook** and **Processed**, then use the Instagram account filter in **Shared inbox**. Confirm the correct workspace, one thread and opportunity, contact with no invented phone number, unread count and timestamp. Test an image, a voice clip and a story reference. Refresh the connection status if access fails. Use **Webhook activity** to review sanitised failure reasons. An administrator with sales management access may replay a routed quarantined item with a reason after fixing the cause. Unsupported events and unknown assets have no replay payload.

## 12. Verify replies

Only after explicit pilot approval, enable the shared dispatcher in the isolated environment. Assign the lead to a test representative. Within 24 hours of a customer DM, send a small text reply and check the actual receiving device. Test quote and authorised media from the same thread. The connector uses [the linked Page Send API](https://developers.facebook.com/documentation/business-messaging/instagram-messaging/features/send-message), `POST /{page-id}/messages` with the IGSID, and `POST /{page-id}/message_attachments` for an upload. Record acceptance, echo and read evidence separately. Pause dispatch again at the end of the pilot.

## 13. Troubleshoot

| Symptom | Action |
|---|---|
| Invalid state, cancelled or redirect mismatch | Restart authorisation in the original workspace and browser. Check the exact registered URI, cookie domain, HTTPS and expiry |
| No eligible accounts | Verify professional status, linked Page, tasks, message access and the assets selected at consent |
| OAuth error 190 or reauthorisation required | Reconnect with a valid token from the configured app. Check data-access expiry and the deployment key |
| Error 10, 200 or 403 | Check scoped permissions, app access level, Page tasks and the standard reply window |
| No webhook | Check the Instagram object, callback verification token, app secret, Page installation, worker and app mode |
| Quarantine with account unavailable | Verify the original connection and app environment before replay. Never reassign an item to another workspace |
| Unsupported, expired or missing media | Inspect the placeholder. Temporary failures back off. Request another copy when the link or type is unusable |
| Rate limit, HTTP 429 | Respect the retry schedule and reduce dispatch pressure |
| Another app controls the conversation | Check Meta conversation routing and business inbox configuration |
| Uncertain or interrupted send | Check the native thread and correlated evidence before any human decision to send again. Do not automatically resubmit |
| Composer unavailable | Check lead assignment, active membership, opt-out, customer interaction time, test or production readiness, dispatch and account linkage |

## 14. App Review and production

For development, use app roles, authorised test accounts and assets permitted under the app's access level. For accounts managed on behalf of other businesses, complete required business verification, [App Review](https://developers.facebook.com/docs/app-review/) and Advanced Access for each requested permission. Supply the reviewer with test instructions and a recording of login, asset selection, inbound capture, a permitted reply, data deletion and disconnect. Confirm privacy policy, data deletion instructions, secure credential storage, retention, deletion, consent records, callback monitoring and incident ownership. Check real webhook delivery in the correct app mode.

Use `INSTAGRAM_PRODUCTION_APPROVED=true` and connect in **Production** only after approval and the [pilot gates](PHASE_12_TESTING.md) are satisfied. The local flag cannot grant Meta permissions or establish delivery.
