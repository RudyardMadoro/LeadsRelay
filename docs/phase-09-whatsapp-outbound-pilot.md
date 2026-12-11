# Phase 9 WhatsApp outbound pilot

Phase 9 extends the verified Phase 8 WhatsApp connection, durable webhook worker and shared conversation. The connector remains pinned to Graph API `v27.0` through `META_API_VERSION`.

## Provider contract used

- Sends use `POST /v27.0/{phone-number-id}/messages`, the server-held bearer token, `messaging_product=whatsapp`, the verified conversation recipient, and `biz_opaque_callback_data` containing a LeadsRelay correlation UUID. A successful response supplies the provider message ID; it is not delivery evidence.
- Free-form service messages are available only while `now` is strictly before the latest qualifying inbound customer's provider occurrence time plus 24 hours. Outbound messages, callbacks and older replayed inbound events do not extend the window.
- Outside that window, the composer requires the exact selected, approved template and language. Template metadata is loaded from the connected WABA. Paused, disabled, stale and unsupported templates remain visible with an explanation and cannot be sent.
- Status callbacks use the `messages` webhook field. `sent`, `delivered`, `read` and `failed` are retained with provider occurrence time and local receipt time. Duplicate or older evidence cannot regress a confirmed state.
- Template sends require recorded WhatsApp consent. Contact opt-out events are append-only, scoped and shared across that contact's opportunities in the workspace.

Official references checked on 11 December 2026:

- [Send WhatsApp messages and customer-service window](https://developers.facebook.com/documentation/business-messaging/whatsapp/messages/send-messages)
- [WhatsApp business phone-number message API](https://developers.facebook.com/documentation/business-messaging/whatsapp/reference/whatsapp-business-phone-number/message-api)
- [Template fundamentals and statuses](https://developers.facebook.com/documentation/business-messaging/whatsapp/templates/overview)
- [WhatsApp message webhooks](https://developers.facebook.com/documentation/business-messaging/whatsapp/webhooks/reference/messages)
- [WhatsApp status webhooks](https://developers.facebook.com/documentation/business-messaging/whatsapp/webhooks/reference/messages/status)
- [WhatsApp opt-in](https://developers.facebook.com/documentation/business-messaging/whatsapp/getting-opt-in)
- [Graph v27.0 WABA message templates](https://developers.facebook.com/docs/graph-api/reference/whats-app-business-account/message_templates)

## Configuration and safe rollout

| Name | Default | Purpose |
|---|---:|---|
| `OUTBOUND_DISPATCH_ENABLED` | `false` | Global kill switch. The composer explains that dispatch is paused and the worker does not call Meta. Enable only for the controlled pilot. |
| `OUTBOUND_MAX_ATTEMPTS` | `5` | Bound for retries that are confirmed safe. Uncertain sends are never retried automatically. |
| `WHATSAPP_SERVICE_WINDOW_HOURS` | `24` | Provider customer-service window; keep at Meta's documented value. |
| `META_TEMPLATE_CACHE_MINUTES` | `15` | Maximum normal template cache age. The worker refreshes the exact template again before dispatch. |

All Phase 8 secrets and connection readiness checks still apply. No recipient, phone number, token or message body is written to operational outbound logs.

### Pause outbound immediately

Set `OUTBOUND_DISPATCH_ENABLED=false` in the deployment configuration and restart/roll out the backend. Confirm the setting by opening an existing WhatsApp thread: reply eligibility must say **Outbound dispatch is paused by the operator**, and queued work must not call Meta. Webhook capture and status retention continue while dispatch is paused.

## Durable outcome rules

The API persists a stable client request ID, content fingerprint, actor, verified connection, lead/contact links and correlation UUID before provider dispatch. Reusing a request ID with the same content returns the existing logical send; changing the content returns `IDEMPOTENCY_CONFLICT`.

The worker rechecks membership, lead access, assignment visibility, connection readiness, service window, consent, opt-out and exact template eligibility before dispatch. It records `DISPATCHING` before the network call. A missing response, transport loss, ambiguous provider 5xx, or abandoned in-flight attempt becomes `UNCERTAIN` and is not issued again. A callback can resolve it only by provider message ID or the opaque correlation UUID. Unmatched callbacks remain in `outbound_status_update` for reconciliation; recipient and timestamp are never used as correlation.

## Two-rep live pilot checklist

Prerequisites: one designated pilot workspace, its verified authorised WABA/phone connection, a healthy public callback, one consenting test recipient, one approved supported template, Rep A and Rep B signed into distinct human accounts, and an operator able to apply the pause procedure above.

1. With dispatch enabled, have the recipient initiate a real enquiry. Rep A opens or claims the linked lead, sends one eligible free-form reply, and confirms receipt out of band.
2. Transfer the lead normally to Rep B. Rep B confirms that Rep A's text, author, evidence-backed state and outstanding work are visible, then sends a reply in the same thread. Confirm both arrived from the intended business number.
3. On a genuinely closed-window conversation, send the exact approved template/language to a consenting recipient. Record the window timestamp actually observed.
4. Record an opt-out through the supported inbound keyword or staff evidence form. Confirm both reps are blocked according to scope after handover.
5. Record only redacted evidence: timestamp, rep alias, internal correlation UUID, expected result, observed result and pass/fail. Record only provider states actually received.

Do not mark the pilot passed until both human reps participate and the callback evidence supports every claimed outcome.
