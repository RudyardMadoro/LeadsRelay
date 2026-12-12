# Phase 9 progress — WhatsApp replies and live pilot

Implemented on 11 December 2026 (Africa/Johannesburg).

## Delivered

- Existing-thread reply composer with one server-side eligibility decision for display, queueing and pre-dispatch recheck; server-resolved recipient/business asset; sending-rep attribution; service-window explanation; exact approved template/language/parameter preview and validation.
- Append-only, sourced and scoped consent/opt-out evidence for inbound and staff-recorded paths. Contact-wide restrictions survive handover and new opportunities; ordinary greetings do not clear an all-WhatsApp opt-out.
- Durable idempotent send intents, content fingerprints, stable correlation UUIDs and actor/lead/contact/connection links. Confirmed-safe retry is bounded; ambiguous or abandoned dispatch becomes visible `UNCERTAIN` work and is never automatically resent.
- Verified webhook status routing with provider occurrence time distinct from receipt time, duplicate retention rules, monotonic visible state, sanitised failures, early/unmatched callback reconciliation and opaque correlation support.
- Shared-thread outbound author, template, queued/accepted/sent/delivered/read/failed/uncertain state, plain-language failure and operator correlation reference. Handover uses the existing assignment visibility rules.

## Migration and API

Flyway `V10__create_whatsapp_outbound_pilot.sql` adds the template cache, append-only messaging preference events, outbound send intent/state, status evidence and the outbound link on existing conversation messages. It is a forward-only additive migration and preserves existing IDs, conversations, messages and lead links.

New workspace-scoped endpoints:

- `GET /api/workspaces/{workspaceId}/inbox/{conversationId}/reply-eligibility`
- `POST /api/workspaces/{workspaceId}/inbox/{conversationId}/replies`
- `POST /api/workspaces/{workspaceId}/inbox/{conversationId}/messaging-preferences`

The reply request accepts the stable ID in `Idempotency-Key` or `requestId`; the header takes precedence when both are supplied. Existing inbound and inbox contracts remain compatible.

## Configuration

`OUTBOUND_DISPATCH_ENABLED=false` is the safe default. `OUTBOUND_MAX_ATTEMPTS=5`, `WHATSAPP_SERVICE_WINDOW_HOURS=24` and `META_TEMPLATE_CACHE_MINUTES=15` are documented in `.env.example` and the Phase 9 runbook. The configured provider contract is Graph API `v27.0`.

## Automated verification

- `backend\mvnw.cmd -Dtest=WhatsAppOutboundIntegrationTests test`: **passed**, 4 tests. Covers service-window boundaries, approved/ineligible templates and parameters, pre-dispatch opt-out, handover visibility, access denial, idempotency, provider response loss without resend, correlation/unmatched callbacks, and duplicate/out-of-order statuses.
- `backend\mvnw.cmd --batch-mode clean verify`: **passed**, 40 tests, 0 failures/errors/skips. Every Spring test database migrated fresh through V10.
- `backend\mvnw.cmd -Dtest=DemoDataSeederTests test`: **passed**, 1 test. A fresh V10 database receives login-ready, representative Phase 1–9 demo data; a second seed run preserves the expected counts without duplicates.
- `MigrationCompatibilityTests`: **passed** inside the full run, upgrading representative V8 inbox data through V9/V10 without changing existing task, reminder, conversation, message or lead links.
- `frontend\npm run lint`: **passed**.
- `frontend\npm test -- --watch=false --browsers=ChromeHeadless`: **passed**, 3 tests.
- `frontend\npm run build`: **passed**, production bundle generated.

The local frontend commands reported that Node 23.5.0 is an odd-numbered non-LTS release. Verification passed, but the documented Node 22.12+ LTS runtime remains the supported development/CI choice.

During the demo-seed follow-up on 11 December 2026, a full regression rerun had no assertion failures but one disposable PostgreSQL container timed out while starting for `WhatsAppInboundIntegrationTests`. The isolated retry then passed all 8 inbound tests. This was treated as a Docker/Testcontainers startup interruption rather than an application failure.

## Live pilot

Status: **Pending — not passed**.

No designated live workspace, authorised business number, consenting recipient, approved template, and two participating human rep sessions were supplied to this implementation session. Automated provider stubs are deliberately reported separately and are not live evidence.

Shortest resume procedure: provision the prerequisites above, set `OUTBOUND_DISPATCH_ENABLED=true`, follow `docs/phase-09-whatsapp-outbound-pilot.md`, and fill this table with redacted observations.

| Step | Timestamp | Rep alias | Correlation reference | Expected | Observed provider evidence | Result |
|---|---|---|---|---|---|---|
| Customer enquiry + Rep A free-form | Pending | Pending | Pending | One reply from intended business number | Pending | Pending |
| Transfer + Rep B continuity/reply | Pending | Pending | Pending | Prior author/state/work visible; one new reply | Pending | Pending |
| Closed-window approved template | Pending | Pending | Pending | Exact template/language accepted | Pending | Pending |
| Opt-out across both reps | Pending | Pending | Pending | Scoped sends blocked after handover | Pending | Pending |

## Outbound pause procedure

Set `OUTBOUND_DISPATCH_ENABLED=false` and restart/roll out the backend. Confirm the thread eligibility response displays the operator-pause reason and that the worker makes no provider calls. This does not stop inbound or status webhook capture.
