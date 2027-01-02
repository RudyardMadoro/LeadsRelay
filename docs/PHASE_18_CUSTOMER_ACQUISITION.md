# Phase 18 · Customer acquisition

## Route enquiries into LeadsRelay

1. Provision a dedicated **internal** sales workspace. Verify ownership, activate it and grant only the intended team workspace access. Confirm contact management, lead management, notes/tasks, available lead capacity and applicable routing entitlements.
2. Configure sales services and the workspace pipeline in the existing workspace settings. A possible progression is New Enquiry → Contacted → Demo Requested → Demo Scheduled → Trial Started → Negotiation → Won or Lost. Use the existing stage categories, transitions and service configuration. Choose eligible teams and active representatives. Configure automatic routing with a fallback team and test the rules.
3. Supply its canonical UUID as `MARKETING_SALES_WORKSPACE` to every backend instance. Keep `MARKETING_WORKER_ENABLED=true` on a processing instance. A blank workspace leaves intake queued. This is an operator-controlled allowlist with one destination. Never use a customer tenant as the destination.
4. With recent platform MFA, open **Platform administration → Customer Acquisition → Configuration**. Select the approved active workspace and active contact and demo services. They may be the same service. Choose the follow-up delay in hours, from 1 to 720, or 0 to disable. Provide a change reason and save. The configuration revision prevents stale writes.
5. Configure only verified public addresses, phone, WhatsApp and social URL. Support and public registration use the existing platform policy. Prices and trial use [commercial settings](PHASE_18_PUBLIC_PRICING.md). Set retention and review consent before enabling any optional collection.
6. Rehearse both forms with synthetic data and a local mailbox. Confirm the original request, contact, opportunity, assignment, internal note, activity and any follow-up. Check unassigned work in the sales workspace. The overview's routing indicator checks the worker, destination and active services. It cannot guarantee capacity or a matching rule.

## Delivery and recovery

A validated submission inserts the enquiry and a transactional email notification. The public success response means the request is stored. Mail and CRM delivery run independently. The notification acknowledges the request without confirming a booking. Request keys suppress repeat submissions from the same form. Separate intentional submissions receive separate notes and may share one lead.

The worker polls every 15 seconds for up to ten due items and up to ten follow-ups. It uses row locks with skip-locked selection. It verifies the allowlisted workspace, lifecycle, service and entitlements each time. It matches normalised email or phone within this workspace. Conflicting identities or multiple open website leads for the same contact and service require review. A unique open match receives a new note. A new opportunity uses the regular intake and assignment flow. The intake source is WEBSITE and the channel is WEBSITE_CONTACT, WEBSITE_PRICING, WEBSITE_ENTERPRISE or WEBSITE_DEMO. Public input cannot choose a workspace or agent.

The lead, note, audit, activity and completed processing state commit together. A configured task is due relative to submission. It waits for an active primary representative on an open lead. Each enquiry retains its task reference to prevent duplicate work. Sales staff should check overdue tasks and the unassigned queue after an outage. Appointment time, channel preference and email marketing consent do not grant permission to send messages through connected channels.

| State | What to do |
| --- | --- |
| PENDING | Verify the worker is enabled and workspace approval matches. Missing configuration defers processing for an hour. Saving a valid destination releases pending work. |
| FAILED | Resolve ambiguous contacts or leads, inactive services, missing rights or capacity. Failures back off from one minute, doubling until six attempts. Inspect the request detail and use **Retry processing** after fixing the cause. |
| PROCESSED | Review sales work through normal workspace permissions. Retry leaves completed intake unchanged. A missing configured task can indicate an unassigned or closed lead. |

Avoid switching the approved workspace with pending work. Pause workers, reconcile the queue, verify the business owner and document the cutover first. Previously created CRM work stays in its original workspace. Keep monitoring mail delivery independently.

## Metrics and interpretation

**Overview** uses UTC dates, inclusive start and end. Exact, case-insensitive source and campaign filters use the first touch. Plan means selected plan, not active subscription. Country applies to registrations and enquiries. Business status applies to registrations only. Enquiry kind selects the contact or demo list. The CSV exports filtered aggregate counts. Details, retries, configuration and exports are audited. A platform role grants no access to the sales workspace inbox.

| Measure | Source and unit |
| --- | --- |
| Visitors, pricing views, plan clicks | Distinct consenting browser session IDs, pricing view events and selection events by occurrence date. Collection disabled with no history is unavailable. These are directional counts. A plan filter restricts events to those carrying the selected code. |
| Starts and completed registrations | Persisted registration rows by creation date and rows with policy acceptance. This measures submitted business profiles, excluding form opens. |
| Verified, onboarded and activated | Registrations with verification, workspace launch and activation timestamps. Outcomes follow the selected registration cohort even when the milestones happened later. |
| Connected channels | Currently connected channel health records for cohort workspaces. A business can have multiple connections. |
| Trials | Cohort workspaces with a trial-start history event. |
| Trial-to-paid and direct paid | First qualifying positive TRIAL_CONVERTED or ACTIVATED settlement per workspace. Requires matching contract, invoice and settlement history, a paid positive invoice and approved manual or verified live provider payment. A partial payment alone, local sandbox or test gateway event does not qualify. This measures activation, not net revenue after refunds. |
| Demos and contacts | Stored submissions by submission date including pending work. The count is per request, even if the contact already exists. |
| Charts | Registration counts by intended plan, top 20 first sources and latest 30 UTC dates with starts. Missing campaign data stays unattributed. |

## Attribution and retention

Analytics and optional email marketing start disabled. Consenting visitors get a random browser session ID in session storage, with a 30-minute inactivity timeout. Public routes contribute a bounded landing path, referring hostname and validated utm_source, utm_medium, utm_campaign, utm_content and utm_term. The first touch stays fixed. A new source, campaign or medium updates the last touch. Unrelated queries, fragments, credentials, messages and complete referrer URLs are excluded. Never put personal data or secrets in campaign names. Browser signals are untrusted. A unique event ID deduplicates retries.

Registration and enquiry records keep accepted attribution. Verification and subscription history link through the registration workspace, so conversion tracking works across browsers without replaying lifecycle events from JavaScript. Analytics rejection removes the session and stops collection. Previously submitted data follows retention. There is no cross-device visitor identification, third-party analytics or automatic marketing enrolment.

The worker runs daily cleanup with a configurable 7–730 days, default 180. It deletes expired visits, clears old registration attribution and removes processed enquiries with no outstanding open-lead follow-up, including their linked notification rows. Unresolved requests are held for operational review. Existing CRM notes, lead history, financial records and audit evidence have independent retention. Include those stores, backups, unresolved requests and consent evidence in the business retention and deletion process. Disabling the worker also pauses cleanup.

## Database changes

[V29](../backend/src/main/resources/db/migration/V29__marketing_acquisition.sql) adds singleton marketing_settings, marketing_enquiry, marketing_visit, queue and reporting indexes, nullable registration intent and attribution, WEBSITE intake and a unique notification reference. Composite keys constrain services, leads and tasks by workspace. System-created tasks and assignment history use an explicit website_generated flag and a null human actor. Other records retain the human actor requirement. Existing registration choices remain empty. No earlier migration or commercial agreement is rewritten.
