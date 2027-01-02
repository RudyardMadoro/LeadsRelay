# Phase 18 · HTTP contracts

Use the existing same-origin Angular proxy and platform session. JSON is the default representation. Validation and conflict errors follow the application error envelope. A raw 404, 413 or 429 may come from the traffic filter. Treat an ambiguous response to a form submission as retryable with the original request ID.

## Anonymous routes

| Method and path | Contract |
| --- | --- |
| GET /api/public/website | Optional sales, support, phone, whatsapp, social, analytics, marketing and privacyVersion. No routing configuration. |
| GET /api/public/pricing | currencies, trialDays, trialName and plans. Each plan carries code, version, name, description, rank, featured, quoteOnly, prices by currency with monthly, annual and saving, limits and features. See [pricing](PHASE_18_PUBLIC_PRICING.md). |
| POST /api/public/contact-enquiries | Valid submission returns 202 with an empty body, including an idempotent replay. |
| POST /api/public/demo-requests | Same as contact plus a future date, time and IANA zone within 366 days. No booking is created. |
| POST /api/public/visits | JSON with UUID id and visitor, page, optional public plan on /pricing and required attribution. Returns 204. Disabled collection stores nothing. |

Submission example using an illustrative local request key and the draft version. Use a fresh UUID per new submission and the current website privacyVersion.

```json
{
  "requestId": "4d24c595-f87b-4268-be03-462a6c5ff3fe",
  "privacyAccepted": true,
  "privacyVersion": "draft-1",
  "marketingConsent": false,
  "website": "",
  "details": {
    "name": "Example Visitor",
    "business": "Sample Company",
    "email": "sales@example.test",
    "channel": "Email",
    "message": "Please explain handovers."
  }
}
```

The optional top-level plan is a visible plan code. The website honeypot must be empty. Name, business, email and message have maximum lengths of 120, 180, 254 and 2,000. Phone and WhatsApp require an international phone number with leading + and 8–15 digits. Other detail keys include country, industry, teamSize, volume, date (ISO local date), time (local time) and zone. Only demo requests take a date and time.

Optional attribution has analytics set to true and first and last objects containing landing, referrer (hostname only), source, medium, campaign, content and term. Tags are limited to 80 characters. Visits cannot assert registration, activation or payment outcomes.

The initial POST /api/registration accepts optional attribution and an optional choice with code, positive version, currency and cycle. A stale selection returns a conflict. Existing registration, verification and joining routes are unchanged otherwise. GET /api/auth/me?optional=true permits a missing session on initial navigation. Protected operations still enforce a session. Onboarding and billing responses may include intent.

## Platform-only routes

Prefix every path below with `/api/platform/acquisition`. Authenticated platform membership and recent MFA are mandatory. Read access requires MFA within 30 minutes. Configuration writes, retries and CSV export require MFA within five minutes.

| Method and path | Contract |
| --- | --- |
| GET /overview | metrics, sources, plans, trend and routing. See [definitions](PHASE_18_CUSTOMER_ACQUISITION.md). |
| GET /enquiries | total and rows, 20 per zero-based page, newest first. |
| GET /enquiries/{id} | Audited submitted details, processing state, timing, optional campaign, consent and task status. |
| POST /enquiries/{id}/retry | No body. Requeue an incomplete item and clear its failure counter. |
| GET /settings | Current settings, approved workspace service options and worker switch. |
| PUT /settings | Current revision, reason, sales, phone, whatsapp, social, analytics, marketing, retention_days, workspace_id, contact_service, demo_service and follow_up_hours. Supply all destination IDs together or leave all null. |
| GET /export | Download acquisition.csv with Group, Metric, Count. No contact data. |

Overview, lists and export accept optional start, end (ISO dates), source, campaign, plan, country and status where applicable. Lists also accept kind (CONTACT or DEMO) and page. A stale settings revision returns 409. Reauthenticate on MFA_REQUIRED.

## Boundaries

The public filter matches methods and paths explicitly, except for normal CORS preflight. The existing origin and browser fetch metadata checks continue to apply to writes. Retain the configured origin, secure session cookies and same-origin proxy. Request limits are 16 KiB on public writes and 32 KiB for initial registration. Fifteen-minute buckets allow 600 public reads, 300 visit submissions and 12 combined form attempts per remote address, plus five new submissions per normalised email. Review proxy client-address handling before going live. No client workspace, prices, payment status or caller-supplied HTML are needed. Keep access logs free of request bodies and sensitive query strings.
