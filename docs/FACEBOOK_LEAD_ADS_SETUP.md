# Facebook Lead Ads Instant Forms

LeadsRelay subscribes a workspace-owned Facebook Page to `leadgen`, stores each signed notification, then retrieves and maps the answers on the shared webhook worker. Every resulting lead starts at New. Its Page, form and external submission ID remain available through assignment changes. A form submission grants no messaging permission.

## Meta assets and access

1. Identify the Meta app and business portfolio, an authorised Page, a published Instant Form, and the person authorised to advertise on the Page. Identify the ad account and its advertiser if campaign fields will be tested. Use synthetic answers and a dedicated test form. [Meta Lead Ads guide](https://developers.facebook.com/docs/marketing-api/guides/lead-ads/)
2. Obtain a **Page access token issued to the same app**. For this connector, grant `leads_retrieval`, `pages_show_list`, `pages_manage_ads`, `pages_read_engagement` and `pages_manage_metadata`. The last permission is needed to install the Page webhook. Meta documents additional `ads_management` and advertiser access for ad-level metadata. A Page owner who customises Leads Access Manager must grant the correct lead access to the people and CRM. Inspect the app, Page and token grants together. [Lead retrieval and scopes](https://developers.facebook.com/docs/marketing-api/guides/lead-ads/retrieving/) · [Page lead access](https://developers.facebook.com/docs/graph-api/reference/has-lead-access/)
3. In App Dashboard configure the Webhooks product, choose **Page**, and subscribe to **leadgen**. Deploy the backend behind HTTPS and enter `https://<public-host>/api/webhooks/meta/facebook` and the server's verification token. Allow the challenge GET and signed POST through the reverse proxy with the original body bytes. The app-level subscription and the Page's `subscribed_apps` installation are both required. [Webhooks for Leads](https://developers.facebook.com/docs/graph-api/webhooks/getting-started/webhooks-for-leadgen/)
4. For customer Pages, establish the app's publication mode, required Advanced Access, App Review, Business Verification where required, and lead-access grants in the actual app dashboard. Record the asset owner and redacted approval evidence. The application keeps production readiness false. A successful token or subscription probe establishes only its observed access. [Meta Lead Ads and review](https://developers.facebook.com/docs/marketing-api/guides/lead-ads/)

## Server configuration

Use the existing database and HTTPS deployment configuration. The root README covers Java, PostgreSQL, PowerShell and Angular startup. Load a managed secret into the backend process for production. The repository's local encryption key is intended for disposable development data. [Local development](../README.md)

| Variable | Purpose |
| --- | --- |
| `META_APP_ID`, `META_APP_SECRET` | Identify the issuing app, inspect tokens and verify signed webhook bytes. |
| `META_WEBHOOK_VERIFY_TOKEN` | Deployment-selected shared challenge token configured in App Dashboard. |
| `META_API_VERSION` | Defaults to `v27.0`, the supported version checked on 12 December 2026. Confirm compatibility before changing it. [Version changelog](https://developers.facebook.com/docs/graph-api/changelog/versions/) |
| `META_APP_ENVIRONMENT` | Existing server-side environment label for routing verified assets. |
| `CREDENTIAL_ENCRYPTION_KEY` | Stable secret used for AES-GCM Page credentials and short-lived raw submission responses. All real Meta connections, including sandbox-labelled Pages, require a private key of at least 32 characters. Use high-entropy secret material and coordinate key replacement with data migration and reconnects. |
| `FACEBOOK_PAGE_CREDENTIALS` | Optional secret JSON object keyed by workspace UUID and then external Page ID. Each Page entry has a display `name` and its `accessToken`. Enables the admin Page picker. |
| `WEBHOOK_WORKER_ENABLED`, `WEBHOOK_POLL_MS`, `WEBHOOK_MAX_ATTEMPTS` | Shared worker controls. Defaults are enabled, 2000 ms and five attempts respectively. |
| `FACEBOOK_RAW_RETENTION_DAYS` | Defaults to 30 days for the encrypted Graph response. Zero disables new raw copies. Expiry runs every six hours. Normalised sales records have a separate lifecycle. |
| `META_BASE_URL` | Defaults to the official Graph HTTPS origin. A loopback substitute is used only for automated tests. |

The provisioned secret has this shape. Replace placeholders in a secret manager. Configure the normal backend process to consume the result.

```json
{
  "<workspace UUID>": {
    "<external Page ID>": {
      "name": "Authorised test Page",
      "accessToken": "<Page token>"
    }
  }
}
```

## Connect and configure

1. Sign in as an active workspace administrator. Select the intended workspace, open **Integrations → Pages and forms**, choose the provisioned Page and its environment, and connect. Additional Pages can be connected independently. The connector checks token validity, expiry, app and Page identity, scopes, form access, and the Page subscription. Meta tokens can be revoked before their advertised expiry time. [Token debugging](https://developers.facebook.com/docs/facebook-login/guides/access-tokens/debugging/)
2. Use **Verify** to repeat the checks. Where an accessible form exists the connector probes its leads edge requesting only an ID. An empty Page stays in `AWAITING_FORM`. When a form becomes available, verify again. Replacing the managed Page token and using **Reconnect** retains the original Page and deduplication identity. **Disable** stops local routing and clears the stored Page token. A Page owner can remove the app subscription or revoke the credential in Meta.
3. Synchronise forms, inspect the questions, create any needed workspace custom fields, select a default service or map a service question, validate the preview, activate a mapping, and enable the form. A refresh follows Graph cursors and retains historical local references for missing forms. [Discovery endpoint](https://developers.facebook.com/docs/marketing-api/guides/lead-ads/create/) · [Mapping guide](FACEBOOK_FORM_MAPPING.md)

## Live acceptance procedure

1. Check that the intended Page and form show up in the correct workspace and that a named operator has authority to generate a test lead. In Meta's **Lead Ads Testing Tool**, choose that Page and form, preview the questions and generate one synthetic lead. The tool requires a compatible app mode and permits one test lead per form at a time. The documented API alternative is `POST /{form_id}/test_leads` with a Page token and appropriate Page role. Only the test lead's owner should remove a previous synthetic test lead. [Testing tool](https://developers.facebook.com/tools/lead-ads-testing/) · [Meta testing instructions](https://developers.facebook.com/docs/marketing-api/guides/lead-ads/testing-troubleshooting/)
2. Track the delivery in Meta. Check Page last receipt, then submission history. Record its internal correlation ID, external lead ID, Page/form, provider time, receipt time and processing history. The worker fetches `GET /{leadgen_id}`. Confirm the question IDs, multi-value answers, active mapping version and resulting lead. Meta-generated test leads generally have no associated ad. Record unavailable ad fields as Unknown. Use an authorised existing test example if ad metadata verification is needed. [Retrieving leads](https://developers.facebook.com/docs/marketing-api/guides/lead-ads/retrieving/)
3. Open Sales and filter by Facebook source, Page or form. Check the initial stage, queue, service, original answers and campaign attribution. Verify that no inbox thread, unread message, or messaging preference was created.
4. Redeliver the **same** signed notification through the approved test harness, preserving the lead ID. Confirm the same submission and one capture activity. In isolated staging, temporarily interrupt Graph retrieval for a second synthetic lead, restore connectivity, and observe a scheduled retry. Use the review actions to correct a mapping and reprocess saved answers. Record replay count and resulting lead IDs. Rate limits can be signalled by status, Graph error codes and retry guidance. [Meta rate limits](https://developers.facebook.com/docs/graph-api/overview/rate-limiting/) · [Error handling](https://developers.facebook.com/docs/graph-api/guides/error-handling/)
5. Assign the lead to Rep A, add a note and an open task, then transfer it to Rep B. Confirm that Rep B can read the original answers, attribution and note, and that the task follows the selected transfer rule. Check Rep A's access after removing their assignment. Keep only redacted evidence and record the date, environment, asset owner, verifier, and outcome.

## API reference

Workspace routes below are relative to `/api/workspaces/{wid}`. A browser uses the existing session cookie. IDs in resource routes are local UUIDs. Page and form filters use their opaque external IDs. The UI provides selectors for both.

| Method and route | Operation |
| --- | --- |
| `GET /integrations/facebook/available-pages`, `GET /integrations/facebook/pages` | Provisioned Page choices and connected Page health. |
| `POST /integrations/facebook/pages` | Connect with `{pageId, environment}`. Trusted provisioning clients may supply a write-only token over TLS. |
| `POST /integrations/facebook/pages/{id}/{verify,reconnect,disable}` | Check, replace credentials, or disable a connection. |
| `POST /integrations/facebook/pages/{id}/forms/sync`, `GET /integrations/facebook/pages/{id}/forms` | Synchronise or list a Page's forms. List accepts search, status, page and size. |
| `GET /integrations/facebook/forms/{id}`, `POST /integrations/facebook/forms/{id}/enabled` | Form details and ingestion switch with a boolean `enabled`. |
| `GET, PUT /integrations/facebook/forms/{id}/mapping` | Retrieve editor data or save a new draft revision. |
| `POST /integrations/facebook/forms/{id}/mapping/{validate,preview,activate}` | Check, simulate safe sample answers, or activate. |
| `GET /integrations/facebook/forms/{id}/mapping/history[/{revision}]` | Paginated version list or one stored configuration. |
| `GET, POST /custom-fields` | List and define reusable typed workspace fields. |
| `GET /facebook/summary`, `GET /facebook/filters` | Operational indicators and visible Page/form filter choices. Use `review=true` for the review scope. |
| `GET /facebook/submissions[/{id}]` | Paged history or details with answers, errors, matching candidates and audit history. Filters include `search`, `pageId`, `formId`, `status`, `campaign`, `failureCategory`, `submittedFrom`, `submittedTo`, `reviewOnly`, `retryEligible`, `sort` (newest or oldest), `page` and `size`. Dates are inclusive UTC calendar dates. |
| `POST /facebook/submissions/{id}/{retry,reprocess,resolve,dismiss}` | Supply `version` and `reason`. Resolve may supply `contactId`, `newContact`, `leadId`, `newOpportunity`, `serviceId`, and `answers` as question keys to arrays. A stale decision returns 409. |
| `POST /facebook/submissions/{id}/redact-answers` | An administrator with sales access can remove the retained answer copies, corrections and raw response using `{version,reason}`. Keep only the privacy case reference in the reason. Deduplication survives removal. |
| `GET /leads/{id}/facebook-submissions` | Original submissions and all touches visible under current lead assignment. |
| `GET /leads/{id}` | Also returns the current `estimatedBudget`, `customFields` and `intakeChannel` under the existing lead access policy. |
| `GET /leads` | Supports `intakeSource=FACEBOOK_LEAD_ADS`, `pageId`, `formId`, `campaign` (name or ID), and submission date bounds. |

The public GET/POST callback uses the absolute route `/api/webhooks/meta/facebook`. Unknown/unroutable Page items remain in operator quarantine with no workspace access. The retry worker and reviewer both lock the same durable work item before changing its submission.

## Privacy and production evidence

Encrypted raw responses expire separately from normalised sales data. The privacy owner must set the case process and retention periods for contacts, lead fields, source answers, audit events, exports and backups. Source-answer redaction affects the submission copies. Handle contact and lead records, historical exports and restored backups in the same privacy case under the controller's policy. Publish the deletion contact and instructions in the app's privacy policy and configure the appropriate app-dashboard deletion mechanism. [Meta data deletion requirements](https://developers.facebook.com/docs/development/create-an-app/app-dashboard/data-deletion-callback/)

Production approval requires a verified public callback, Page and leads access, a successful synthetic capture and handover, reviewed app permissions, secrets rotation and recovery ownership, a tested privacy process, and monitoring for old pending reviews and repeated retrieval failures. The local verification results and outstanding live evidence are in the progress report. [Phase 10 progress](PHASE_10_PROGRESS.md)
