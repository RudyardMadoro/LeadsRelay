# LeadsRelay Product Requirements

| Field | Value |
|---|---|
| Version | 1.0 draft for review |
| Date | 10 December 2026 |
| Product | LeadsRelay, an independent project |
| Audience | Product owners, developers, testers and pilot service providers |
| Windows workspace | `C:\codes\LeadsRelay` |
| Git repository | [RudyardMadoro/LeadsRelay](https://github.com/RudyardMadoro/LeadsRelay) |

## 1. Product intent

LeadsRelay helps service providers turn social enquiries into tracked sales opportunities. A company advertises a service on Facebook or Instagram, and a potential client submits a lead form or starts a conversation, often on WhatsApp. LeadsRelay captures the enquiry, routes it to the right sales representative or team, and tracks follow-up through qualification and conversion.

**Core requirement.** Any authorised representative taking over a lead must immediately see its retained conversations, internal notes, outstanding tasks, stage changes and assignment history. A lead can have several active representatives. Each lead has a single accountable primary owner whenever it is assigned, with additional representatives able to collaborate.

**Confirmed scope.** The initial channel family is Meta. It includes WhatsApp, Facebook Messenger, Facebook lead capture and Instagram. Business-specific fields, pipelines and routing should be configurable. LeadsRelay is independent of Trion Technologies.

**Proposed for review.** The phase order, role defaults, pipeline stages, primary-owner rule, reporting definitions and operating targets in this draft are proposed defaults. Implementation status is unverified. The existing product-planning workspace can use these requirement IDs for tracking.

## 2. Release scope

| Priority | Meaning | Scope |
|---|---|---|
| P0 | First operational pilot | Workspace isolation, roles, manual capture, WhatsApp Cloud API, lead list and detail, shared inbox, multi-rep assignment, handover, pipeline, notes, tasks, reminders, baseline reporting and integration operations |
| P1 | Complete the initial Meta channel scope | Facebook Lead Ads Instant Forms, Facebook Page Messenger, Instagram professional messaging, form mapping, configurable routing, CSV export and reporting refinements |
| P2 | Post-launch candidates | Non-Meta channels, multilingual templates, advanced automation, lead scoring and integration APIs for external CRMs |

The proposed first pilot starts with WhatsApp to validate lead continuity. Completion of the initial Meta release requires the P0 and P1 channel paths to pass their own production-readiness checks. Facebook Page messages and Facebook Instant Form submissions are separate capture flows. An Instagram DM and an Instant Form submission attributed to an Instagram placement are also separate flows. Ad management, campaign spend optimisation, bulk outreach, accounting and billing are outside the initial release.

## 3. Users and access

| Capability | Workspace admin | Sales manager | Sales representative | Reporting viewer |
|---|---|---|---|---|
| Configure users, roles, connected assets and workspace settings | Yes | By delegated permission | No | No |
| View leads and full timelines | Workspace, subject to sales-data permission | Managed teams and their unassigned queues | Leads with active assignment or explicit authorised access | No by default |
| Assign, reassign and transfer lead ownership | With sales-management permission | Within managed scope | Accept, claim or request transfer where policy allows | No |
| Reply, add notes, manage tasks and change stage | With sales-data permission | Within managed scope | Within assigned scope and role permissions | No |
| View dashboards and export data | By permission | Managed scope, export by permission | Own permitted scope | Aggregate view by default, export by permission |

- **IAM-01 · P0 — Workspace isolation.** Every lead, contact, team, message, note, task, export, asset and rule belongs to a workspace. The server derives access from authenticated membership and role grants and scopes data queries before returning results. Workspace selection must validate membership. An asset event must resolve through a verified asset-to-workspace connection.
- **IAM-02 · P0 — User lifecycle.** Admins can invite, activate and suspend colleagues, grant roles and assign teams. Suspension terminates access and surfaces leads and tasks requiring reassignment. Historical actions retain the original author identity or a retained attribution label.
- **IAM-03 · P0 — Handover access.** Activating an assignment grants access to the authorised retained lead timeline, including content authored before the assignment. Ending an assignment revokes access unless another current grant applies. Historical export links and media access must also be checked at retrieval.
- **IAM-04 · P0 — Audit.** Log membership changes, assignment and stage changes, exports, connector changes, merge operations and data deletion actions. Record actor, time, workspace, entity, action, relevant changed fields and reason where required. Restrict audit access and exclude credentials and raw message bodies from audit entries.

## 4. Intake, identity and channel integration

### 4.1 Shared intake rules

- **CAP-01 · P0 — Manual capture.** Permitted users can create a lead with a contact name or identifier, at least one contact method or recorded reason for its absence, service interest, source and optional context. The result enters the default pipeline as New, with a primary owner if a valid assignment applies or an unassigned queue entry otherwise.
- **CAP-02 · P0 — Contact and lead identity.** A contact can have several identifiers and several leads over time. Match an incoming sender to a contact using verified channel identity scoped to the connected asset, or an explicitly linked contact identity. Route subsequent messages to the existing conversation. Where several open opportunities could apply, show them for review and preserve the incoming message once. Allow a new opportunity for a distinct enquiry under an existing contact.
- **CAP-03 · P0 — Deduplication.** Repeated deliveries of the same external event, message or form submission must create one corresponding business record. Distinct external events from the same sender remain distinct. Normalised phone numbers or emails can surface possible duplicates within a workspace. Cross-channel identity linking or merging requires confirmation when the evidence is ambiguous. Preserve source records, references and audit history.
- **CAP-04 · P0 — Attribution.** Record intake channel and connected account, original received time and source type. Capture campaign, ad, placement, referral and form identifiers where the provider supplies them. Keep first touch and subsequent touches distinguishable. Display missing attribution as unknown. For example, a Facebook ad that opens WhatsApp can produce WhatsApp intake with Facebook ad attribution.
- **CAP-05 · P1 — Manual reconciliation.** Authorised managers can review unmatched events and suspected duplicates, link or create records, and see the reason an event needs attention. Use the original event identity on reprocessing.

### 4.2 Initial Meta integrations

| ID | Channel | Functional requirement | Acceptance evidence |
|---|---|---|---|
| META-01 · P0 | WhatsApp Cloud API | Connect a workspace’s authorised WhatsApp Business asset and phone number. Ingest inbound messages and supported media references, retain referral data when supplied, and receive delivery updates for outbound messages. Permit eligible replies and approved template sends. | A click-to-WhatsApp test enquiry appears in the correct workspace. A rep replies through the connected number and sees the provider-supported status in the timeline. |
| META-02 · P1 | Facebook Lead Ads | Consume the lead submission notification, retrieve authorised form answers and map them to standard or custom fields. Preserve form and lead identifiers and supplied campaign metadata. Create a lead even when no conversation exists. Route missing mandatory mappings to review without dropping submissions. | A test Instant Form submission produces one lead with the mapped data and original form ID. Replaying the notification creates no duplicate. |
| META-03 · P1 | Facebook Messenger | Connect an authorised Facebook Page. Capture inbound messages and supported referral details, maintain Page-scoped conversation identity and send replies subject to the channel’s eligibility rules. | Messages for two connected Pages appear in their respective workspaces. An eligible reply returns to the correct Page thread. |
| META-04 · P1 | Instagram | Connect an eligible Instagram professional account via a supported Meta integration. Capture DMs and supported media or referral metadata. Send eligible replies from the connected account. Expose unsupported event types without silently treating them as leads. | A test DM opens a thread in the correct workspace. A supported reply appears on Instagram. Unsupported events remain diagnosable. |

### 4.3 Connection and event processing

- **INT-01 · P0 — Connector setup.** Admins can view connected account, environment, health, configuration state, last successful event and reconnect action. Validate ownership, scopes and subscriptions before displaying Connected. Record test mode independently of production readiness. Each connection must have a documented asset owner, required permission set and production approval evidence.
- **INT-02 · P0 — Webhook intake.** Support the provider’s callback verification and validate incoming event authenticity. Resolve the connected asset server-side. Persist accepted events durably before acknowledging them. Process batched items independently, correlate incoming statuses to the originating outbound message and retain provider occurrence time alongside receipt time. Handle duplicates and out-of-order events without regressing the current displayed status.
- **INT-03 · P0 — Failure and recovery.** Retry transient errors using bounded backoff and applicable provider retry guidance. Quarantine events that reach the retry limit or have invalid mapping. Surface a redacted reason, affected connection and next action. Give authorised operators safe replay with audit and idempotency. A failed integration must leave manual intake and existing lead histories available.
- **INT-04 · P0 — Outbound eligibility.** Validate the channel’s current rules, conversation window, opt-in or opt-out, and template eligibility at send time. Show the rep why a send is unavailable and any eligible action. Opt-out evidence includes source, time and scope. A teammate’s assignment cannot override an opt-out or provider restriction.
- **INT-05 · P0 — Send integrity.** Persist the outbound draft or send request with a stable request ID. Suppress duplicate submission from double-clicks or repeated client requests. Record provider acceptance and the corresponding message ID when available. Where a timed-out request has an uncertain outcome, show it as uncertain and reconcile before retrying if a retry could duplicate the customer message.
- **INT-06 · P1 — Extensibility.** Represent channels using common inbound message, outbound result, lead submission and connection-health concepts. Each connector declares its capabilities and retains provider identifiers. A future connector should reuse contact matching, assignment and audit workflows.

Meta dependency references are listed in §13. Permissions, eligible assets, message rules and production access must be checked against the chosen integration path and API version during setup.

## 5. Sales workspace and lead continuity

- **LEAD-01 · P0 — Lead list.** Show name or identifier, service, intake channel, current stage, primary owner, last customer activity, next follow-up and overdue or unread indicators. Support scoped search and filters for stage, channel, service, team, owner, unassigned, overdue and date range. Preserve filters on return from lead details.
- **LEAD-02 · P0 — Lead detail.** Show contact methods, source, pipeline, owner, collaborators, custom fields, next action and open tasks. Provide a chronological timeline for customer messages, internal notes, tasks, assignment changes and stage changes. Include actor, timestamp, channel and delivery details where available. Paginate older events without changing chronological order or losing the reader’s place.
- **LEAD-03 · P0 — Shared inbox.** Provide unassigned, assigned-to-me and permitted team views. Display unread state and latest customer activity. Open the lead context and relevant channel thread together. Clearly distinguish customer-facing replies from internal notes. Retain message author attribution for each rep.
- **LEAD-04 · P0 — Replies and media.** Reply from the existing thread using its connected business asset. Display supported media with authorised retrieval. Provide a visible placeholder for unsupported, expired or unavailable attachments. Show queued, accepted or sent, delivered, read, failed or uncertain states only when supported by evidence.
- **LEAD-05 · P0 — Continuity and concurrent work.** Sales activities belong to the lead and channel thread independently of current ownership. When Rep B takes over from Rep A, B sees the complete retained and authorised timeline immediately and can continue the same conversation. If two reps submit conflicting owner or stage edits, detect the stale change and show the current state before allowing a new update. Surface recent outbound activity to help prevent overlapping replies.
- **LEAD-06 · P0 — Archive and reopen.** Allow authorised users to close or archive leads, with reason capture when configured. Archived leads stay discoverable through permitted filters. When an archived or closed lead receives a new message, preserve it and apply the configured reopen or manual-triage policy without silently overwriting the prior outcome.

## 6. Assignment, pipeline and follow-up

### 6.1 Ownership and routing

- **OWN-01 · P0 — Assign one or more reps.** A lead may be unassigned or have exactly one active primary owner and zero or more active collaborators. Require active workspace membership and valid team or service eligibility. Block duplicate active assignment records for the same rep and lead.
- **OWN-02 · P0 — Transfer.** The manager selects the new owner, retention of the previous owner as collaborator, and a transfer reason. Update membership, ownership, audit and notifications consistently. Show all open tasks, retain their owners by default, and offer explicit reassignment. A transfer to an inactive user fails without changing the current owner or tasks.
- **OWN-03 · P0 — Unassigned queue.** Store every captured lead that cannot be routed. Show reason, time waiting and permitted managers. Claiming is allowed only where enabled and must be atomic so two reps cannot become primary owner.
- **OWN-04 · P1 — Assignment rules.** Admins can create ordered rules by channel, source, service, region, campaign or configured field. Supported actions include assign to a person, assign to a team queue and round-robin among eligible active members. Apply the first matching enabled rule. If the result is unavailable, use a configured fallback queue. Persist the rule version and routing reason. Rule edits affect future routing unless an authorised user explicitly reroutes an existing lead. A repeated intake event must not advance round-robin twice.
- **OWN-05 · P1 — Coverage and escalation.** Allow managers to pause routing to absent reps, inspect ageing unassigned leads and configure reminders for leads awaiting ownership or first response. Changing availability must not remove access to existing work by itself.

### 6.2 Pipeline and work management

- **PIPE-01 · P0 — Default pipeline.** Seed New → Contacted → Qualified → Proposal sent → Won or Lost. A workspace can change labels, order and permitted transitions. Support additional stages and a qualifying outcome category for reporting. Make board and list updates obey the same validation rules.
- **PIPE-02 · P0 — Stage history and outcomes.** Record stage entry and exit time, actor and reason when required. Capture close date and optional value with currency for Won and a configurable reason for Lost. Preserve history during reopening and track the reason. When a stage is retired, require mapping of active records and preserve historical stage labels and reporting identifiers.
- **TASK-01 · P0 — Notes.** Authorised reps can add internal notes to the lead. Show author, creation time and any permitted edit or redaction marker. Notes remain visible to authorised successors. Posting a note must never send it to the customer.
- **TASK-02 · P0 — Follow-up work.** A lead supports multiple tasks with title, type, due time, assignee, status, priority and completion timestamp. Assign tasks only to someone with lead access. Show open and overdue tasks in the lead and on the assignee’s work list. A lead transfer must leave each open task with an eligible assignee or visibly flag it for reassignment.
- **TASK-03 · P0 — Reminders.** Provide in-app reminders for assignment, upcoming follow-up and overdue tasks. Suppress duplicates for the same task and schedule. Cancelling, completing or rescheduling a task must invalidate any pending reminder for the previous due time. Store event time consistently and display it in the configured timezone. External customer follow-ups require a separate authorised send.

## 7. Workspace configuration

- **CFG-01 · P0 — Workspace setup.** Configure business name, timezone, teams, service catalogue, default pipeline, default intake queue and enabled channels. Each workspace has independent settings, including field values and roles.
- **CFG-02 · P0 — Custom lead fields.** Support text, number, date, boolean and picklist fields with stable keys, labels, defaults and required settings. Apply validation in server and UI workflows. Evaluate completeness when a relevant stage transition or manual save occurs. For an incomplete inbound payload, capture the lead and show missing information for review. Renaming a field preserves values. Archiving it hides it in new entry while retaining history as permitted.
- **CFG-03 · P1 — Configurable behaviour.** Support per-pipeline transition rules, stage-specific required fields, multiple pipelines where needed, assignment criteria and reminder thresholds. Validate configuration before activation and record changes. Provide a routing preview using a sample lead with matched rule, outcome and fallback.
- **CFG-04 · P1 — Reusable setup.** Provide a neutral default configuration that a provider can adapt without code changes. For example, a renovation business can track Quote sent and Site visit date while a training provider can use Consultation booked and Course interest. Both reuse the same lead and handover flow.

## 8. Reporting and product tracking

### 8.1 Sales dashboards

| ID | Metric | Definition |
|---|---|---|
| RPT-01 · P0 | Leads captured | Distinct leads created in the selected period, grouped by first intake channel or supplied campaign |
| RPT-02 · P0 | Pipeline and stage ageing | Current open leads per stage and elapsed time since each entered its current stage |
| RPT-03 · P0 | First-response time | First eligible human outbound reply minus first inbound message for messaging leads. Report unresponded leads separately. Track time to first recorded contact separately for form-only and manual leads. |
| RPT-04 · P0 | Follow-up workload | Open, due and overdue tasks plus leads without assigned primary owners. Group by current assignee or queue. |
| RPT-05 · P1 | Conversion | Won leads divided by Won plus Lost for a selected close-date period. Count each lead once using its latest applicable close event and show numerator and denominator. |
| RPT-06 · P1 | Handover and rep activity | Transfers by event actor and team, backlog by current owner, and replies by sending rep. Preserve historical attribution if ownership changes. |

Dashboards must display the date basis and applicable timezone. Filters and exports obey the same workspace and role scope. Exports require separate permission and create an audit event. Results must drill down to authorised matching records. Show unknown attribution and zero-denominator cases explicitly. Use a deterministic test dataset to verify totals for reopened, reassigned and multi-rep leads.

### 8.2 Requirements and implementation workspace

- **PLAN-01 · Project tracking.** Track requirement ID, title, feature area, priority, phase, owner, status, dependencies, acceptance criteria, test references, blockers, review notes, decisions and evidence links.
- **PLAN-02 · Project tracking.** Permit editing requirements and implementation status, adding notes, filtering by phase, feature area, priority or status, and comparing baseline phase scope with verified completion. Suggested statuses are Proposed, Approved, In progress, Blocked, Ready for verification and Verified.
- **PLAN-03 · Project tracking.** Keep planned scope and implementation evidence traceable. A requirement marked Verified must link to a test result, review artefact or demo record. Store decision owner, date and rationale and record any scope change that affects the baseline. Use this model in the project planning workspace established in the earlier Sites discussion.

## 9. Data and operating requirements

### 9.1 Core records

| Record | Required relationships and invariants |
|---|---|
| Workspace, user, membership, team | Membership grants role and team scope. A suspended member retains historical attribution. |
| Contact and channel identity | A contact can have multiple verified or manually linked identifiers. Provider identity includes connection and identifier scope. |
| Lead, source and pipeline | A lead belongs to one workspace and one contact. Track initial source, subsequent touches, stage history and outcome. |
| Assignment and history | Preserve effective dates, role, actor and reason. Permit at most one active primary per lead. |
| Conversation, message and attachment | Conversation identifies channel, connected asset and participant. Keep immutable external references and link messages to the lead context. Attachments require scoped access. |
| Integration connection and event | One verified workspace routing target per inbound asset binding. Preserve provider identifiers, processing attempts and traceability. |
| Note, task, reminder and audit event | Link to lead or affected object. Keep authorship and lifecycle history. Configured retention and redaction apply. |
| Custom field and rule version | Use stable identifiers for reporting and recorded history. Validate changes before activation. |

A pilot release must provide an agreed lifecycle for multiple leads sharing a single conversation, including which prior messages can be viewed by a newly assigned rep. Defaults should favour continuity within a lead while preventing unrelated or unauthorised disclosure across leads or teams. Require explicit linkage when historical messages from a different opportunity are needed.

### 9.2 Quality attributes

| ID | Requirement | Verification |
|---|---|---|
| NFR-01 · P0 | Enforce access on server APIs, search, notifications, media and exports. Protect credentials in a server-side secret store, encrypt traffic and appropriately protect storage. | Test denied cross-workspace reads and writes, expired media links, suspended-user access and redacted operational events. |
| NFR-02 · P0 | Define approved retention and deletion for raw events, customer messages, media, exports, backups and audit records. Support authorised access, correction, export and removal workflows with audit minimisation. | Exercise one complete deletion and one data export against pilot policy. Verify lifecycle for search results, downloaded links, replay and retained backup copies. |
| NFR-03 · P0 | Establish a pilot load profile. Proposed targets are p95 under 2 seconds for scoped lead list and detail reads and p95 under 10 seconds from durable event receipt to in-app visibility for healthy connections and locally processable messages. | Measure end-to-end under the agreed data volume and burst profile. Report upstream delays and form-fetch latency separately. |
| NFR-04 · P0 | Instrument per-connection success, event delay, backlog age, retry counts, failures, authentication problems and outbound result. Use correlation IDs without logging raw personal message content. | Trigger expired credentials, a transient outage and a retry exhaustion. Verify alerts and operator recovery. |
| NFR-05 · P0 | Define backup cadence, recovery time, tolerated data loss and incident ownership before a live pilot. Proposed pilot objectives are recovery within 4 hours and up to 1 hour of data loss after a declared disaster, subject to hosting validation. | Restore to an isolated environment. Verify tenant isolation, lead histories, audit, attachments and safe handling of recovered queued events. |
| NFR-06 · P0 | Support keyboard navigation, visible focus and labelled controls across inbox, lead list and detail. Provide status text alongside colour and make frequent workflows usable on narrow screens. | Complete capture, assignment, reply and follow-up with keyboard navigation. Check narrow-screen layouts with longer names and messages. |
| NFR-07 · P1 | Separate local development, test and production credentials and channel assets. Track provider API version, renewal or reconnect process and changes in supported capabilities. | Validate test versus live segregation, rollback and a documented API or credential change rehearsal. |

## 10. Delivery phases and release gates

| Phase | Scope | Dependencies | Exit evidence |
|---|---|---|---|
| 0. Product and integration discovery | Agree pilot provider, launch scope, team roles, minimum data fields and initial routing. Inventory Meta business assets, sandbox access, provider permissions and approval path. | Pilot owner and a Meta developer or business admin. | Approved P0 scope, decision log and test assets with named operators. |
| 1. Workspace and manual lead flow | Implement memberships, workspace isolation, standard fields, pipeline and manual lead capture. Add manual assignment, activity history and basic list filters. | Phase 0 role and data decisions. | Manual lead reaches Won or Lost and passes isolation and audit checks. |
| 2. WhatsApp pilot path | Implement connection setup, webhook intake, shared thread, outbound and delivery handling, and integration health. | Phase 1 and a tested WhatsApp asset with a reachable callback. | Live-like inbound and outbound test plus replay, expiry and failure recovery evidence. |
| 3. Sales operations pilot | Complete multi-rep collaboration, handover, notes, tasks, reminders, dashboard and configurable pilot fields. | Phases 1–2 and sample real-world lead journeys. | End-to-end user acceptance, production WhatsApp access and approved pilot operating targets. |
| 4. Meta expansion | Add Instant Forms, Messenger and Instagram, form mapping, routing rules, reconciliation and exports. | Per-channel assets, permissions, production access and review evidence. | Every connector passes isolation, send or ingestion tests, attribution and retry cases. |
| 5. Broader rollout | Validate onboarding across two provider configurations, recovery, performance, retention and support handoff. | Phase 4 and an agreed support owner. | Signed rollout checklist, rollback and recovery verification, and approved outstanding issue list. |

Open dependency states should remain **Pending verification** until supported by evidence. Provider approval delays block the affected live connector. Manual workflows, sandbox work and other independently approved connections can progress.

## 11. Acceptance tests and sign-off

| Test | Requirements | Scenario and pass condition |
|---|---|---|
| AT-01 | IAM-01, IAM-03, NFR-01 | As a rep in workspace B, reference a lead, search result, media link and export from workspace A. Each request denies access without exposing customer data. |
| AT-02 | META-01, CAP-02, CAP-04, INT-02 | Send a WhatsApp enquiry with referral metadata, deliver the same event repeatedly, then send a second distinct message. Verify one lead, one conversation, two messages and retained supplied attribution. |
| AT-03 | META-02, CAP-03, CAP-05 | Submit a Facebook Instant Form, simulate a temporary fetch error and replay after recovery. One form lead is created, mapped fields survive and no messaging history is fabricated. |
| AT-04 | META-03, META-04, INT-04 | Send a Messenger message and Instagram DM to distinct test assets. Both are routed correctly. An eligible reply works in each. Restricted sends are blocked with an explanation. |
| AT-05 | OWN-01, OWN-02, LEAD-05, TASK-02 | Rep A replies, adds a note and schedules follow-up. Add Rep B as collaborator, then transfer primary ownership to B. B sees all retained activity, can reply on the same thread and can see the remaining task and its owner. Access for A follows the retention-of-assignment choice. |
| AT-06 | OWN-02, OWN-03, LEAD-05 | Race two claims for an unassigned lead and attempt a transfer to a suspended rep. One claimant becomes primary and the invalid transfer preserves valid ownership and tasks. |
| AT-07 | INT-03, INT-05, NFR-04 | Simulate an expired token, provider throttling and a timeout after a send reaches the provider. Health shows actionable state, replay is audited and an uncertain outcome does not generate an automatic duplicate send. |
| AT-08 | INT-02, LEAD-04 | Deliver a read status before a sent status, repeat one of them and ingest an unsupported attachment. The message retains the best confirmed displayed state, duplicate updates are harmless and the attachment placeholder is visible. |
| AT-09 | CFG-02, CFG-03, PIPE-02 | Configure a required qualification field, receive an incomplete inbound lead, then try to qualify it. Intake succeeds, the transition is blocked until completion and retiring a stage preserves its history. |
| AT-10 | TASK-01, TASK-03 | Post an internal note, reschedule a follow-up and complete it before the new due time. No external message is sent and neither pending reminder fires. |
| AT-11 | RPT-01–06 | Use a fixture with duplicate deliveries, collaborators, transfers, reopened leads and unknown attribution. Verify dashboard totals, drill-down, export scope and the selected close-date definition. |
| AT-12 | OWN-04, CFG-03 | Intake events against overlapping assignment rules, unavailable reps and round-robin. Confirm deterministic order, correct fallback, preserved routing history and no second rotation on replay. |
| AT-13 | NFR-02, NFR-05 | Run a data export and deletion case and a recovery exercise. Verify that deleted content cannot be reintroduced by routine replay or restored into live access without the approved recovery controls. |

Test requirements include unit coverage for matching, eligibility, time calculations and routing, integration tests for Meta payloads and delivery failure, role-based end-to-end journeys, and live-like sandbox checks for each connector. Record the tested environment, requirement IDs, test data, expected and observed outcome, date and evidence link. Sign-off requires verified P0 cases for the pilot, verified P1 channel cases for initial Meta release, and a documented owner and disposition for any deferred issue.

## 12. Decisions to close

| Decision | Proposed starting point | Decide before |
|---|---|---|
| Which provider and teams pilot the product? | Start with one service provider and at least two sales reps to exercise real handovers. | Phase 0 sign-off |
| Who can see unassigned and cross-team leads? | Manager visibility limited to managed queues, with rep claim allowed only by policy. | Phase 1 sign-off |
| How should repeat enquiries and multiple open opportunities be handled? | Keep separate leads for distinct requests. Route ambiguous messages to review. Approve a historical conversation access policy before enabling multiple concurrent opportunities. | Phase 2 sign-off |
| Which Meta assets and production access model will be used? | Establish a supported setup path per channel and register the asset owner, required permissions and approval status. | Before live activation of each channel |
| How much prior history is expected? | Phase the pilot around conversations captured by LeadsRelay. Assess historical import and channel-specific limitations separately. Make coverage dates visible to reps. | Before pilot onboarding |
| Which stages and service data are mandatory? | Use the default pipeline, then confirm required fields at qualifying and closing stages with the pilot team. | Phase 3 sign-off |
| Which privacy and recovery targets apply? | Approve retention periods, consent model, data handling ownership, load profile and recovery objectives with the pilot owner. | Before storing live customer data |
| What constitutes one conversion after a reopening? | Attribute a lead to its latest close event for the operational conversion metric and preserve all close events in history. | Before reporting sign-off |

## 13. References

- **Project discussions.** Design Leads Management System, Facebook WhatsApp Lead Integration, WhatsApp API Webhooks Overview, Create Leads Workspace, Lead Management Tech Stack and the Windows workspace confirmation.
- **WhatsApp Business Platform.** [Meta developer documentation](https://developers.facebook.com/documentation/business-messaging/whatsapp/overview/)
- **Facebook Lead Ads.** [Meta Lead Ads and lead retrieval](https://developers.facebook.com/docs/marketing-api/guides/lead-ads/v2.9/)
- **Facebook Messenger.** [Meta Messenger webhook documentation](https://developers.facebook.com/docs/graph-api/webhooks/getting-started/webhooks-for-messenger/)
- **Instagram Messaging.** [Meta developer documentation](https://developers.facebook.com/documentation/business-messaging/instagram-messaging/)
