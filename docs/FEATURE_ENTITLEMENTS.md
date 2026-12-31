# Feature entitlements and metering

## Authorization sequence

1. Resolve a session or the existing authorized worker. Resolve workspace and membership, lifecycle, role and grants. Only authorized workspace administrators get the billing recovery path. Platform actions require separate platform MFA.
2. Apply the commercial hold and subscription status. The business lifecycle takes precedence. Delivery reconciliation, consent withdrawal and privacy work have their own paths.
3. Resolve the effective flags and limits. An operator override replaces a value. It never adds a role or lifts suspension.
4. Check quotas as the business transaction writes a resource. Rollback undoes usage and the record together.

EntitlementService implements the existing WorkspaceEntitlements policy. The authenticated HTTP path supplies capability context for ordinary CRM requests. Explicit service calls cover manual lead creation, retained collaborators on handover, collaboration, routing, CSV, commission reporting, connector intake, outbound dispatch and reminder processing. Recheck the service or worker entry point when adding a new capability. The Angular session carries only a status summary, dates, display name, flags and allowances for eligible memberships. The scope guard, FeatureGateComponent, inline notices and SubscriptionStore guide users. A visible session polls every minute and the billing page refreshes after changes. The backend reads PostgreSQL on each decision, so there is no stale entitlement cache.

## Resolution

The plan version ID on the contract determines baseline flags and limits. Publication alone does not affect a subscriber. billing_terms resolves an alternative target version for previews. For each key the latest matching start time wins, then the greatest override ID breaks ties. The interval includes starts and excludes ends. Expired rows remain for history and the previous applicable value becomes effective again. A flag accepts 0 or 1. A numeric allowance is an absolute integer, with −1 meaning unlimited. To add ten seats to a five-seat account, enter 15. Supply a reason. The operator, window and old and new values are retained.

The catalogue includes LEAD_MANAGEMENT, MANUAL_LEAD_CAPTURE, CONTACT_MANAGEMENT, SHARED_INBOX, WHATSAPP_INTEGRATION, FACEBOOK_LEAD_ADS, FACEBOOK_MESSENGER, INSTAGRAM_MESSAGING, MULTI_REP_ASSIGNMENT, LEAD_HANDOVER, CUSTOM_PIPELINES, CUSTOM_FIELDS, AUTOMATIC_ROUTING, NOTES_AND_TASKS, REMINDERS, BASIC_REPORTING, ADVANCED_REPORTING, COMMISSION_REPORTING, CSV_EXPORT, AUDIT_LOG_ACCESS, PRIORITY_SUPPORT and DEDICATED_SUPPORT. Connector availability is independent of feature grants from Meta. Basic reports cover overview, leads, channels, pipeline, volume, conversions, outcomes, tasks and services. Commission data requires its own flag and existing reporting permissions. Existing rules are retained if automatic routing stops. An unowned incoming lead stays in the unassigned queue. Existing collaborator history remains accessible.

## Metrics

| Key | Counted resources | When capacity returns |
| --- | --- | --- |
| USERS | Active memberships plus unexpired, unrevoked pending invitations | Membership suspension, invite revocation or expiry |
| LEADS | Successful distinct lead inserts in the UTC month | First instant of the next UTC calendar month |
| CHANNELS | Distinct enabled provider and external asset pairs | Disconnect or disable an asset |
| PIPELINES | Unarchived sales pipelines | Archive |
| RULES | Enabled, unarchived routing rules | Disable or archive |

Accepting an invitation marks the invitation accepted before inserting the membership inside the same transaction. An over-limit activation rolls both operations back. Capacity comes from current rows, so ordinary edits and reductions do not consume new units. A database trigger locks the subscription and tests increased capacity. A lead insert upserts the month bucket and fails the transaction if the result exceeds the limit. Lead edits, transfers, webhook duplicates and messages on an existing lead do not add usage. A distinct opportunity for the same contact counts. Deleting a record never credits the month. The month is independent of trial status, paid period and interval. There is no workspace creation quota because a workspace is the entire billing owner.

The API returns used, limit, unlimited, remaining and percent for bounded resources and the next reset for LEADS. Above-limit usage is visible, with remaining clamped to zero. The default 80, 90 and 100 percent notices are unique per account, UTC month, metric and threshold. Unlimited and zero-cap metrics do not send threshold email. To add a metric, define its catalogue type, backfill its version terms, implement its transactional write path and its billing_usage projection, then add tests and labels. There are no message, storage or AI counters.

## Inbound safety

Provider verification, deduplication, persistence and acknowledgement precede CRM processing. WhatsApp statuses and Messenger or Instagram delivery, read, echo and withdrawal processing stay independent of paid capture. A customer opt-out keyword is processed without forcing a new opportunity. A failed CRM transaction rolls back. IntegrationService reclaims the still-eligible item and records QUARANTINED, billing_blocked_at and a safe reason in a separate transaction. The unique item key and receipt survive. Normal polling ignores that state. An administrator notice is coalesced per UTC day.

Use **Billing & Subscription → Overview** to inspect blocked items and request replay. The worker also checks a bounded batch of 25 per workspace for recovery. It requires the current workspace, enabled connection, unexpired receipt, current flags and lead headroom for a quota failure. It requeues the original ID. The normal processor reruns matching, deduplication, quota checks and channel eligibility. A failed replay does not create a second event. Ordinary webhook replay cannot bypass the billing marker. No delayed outbound send is generated by replay. Dispatch still rechecks channel eligibility, membership and consent.

Receipt expiry is the retention boundary, normally 30 days. The worker clears blocked item content and expired receipt payloads, dismisses unresolved Facebook submissions with sensitive answers scrubbed, marks expired items ineligible and records an operational failure and notice. Provider media or Lead Ads data may expire sooner. Monitor oldest blocked items and recover before expiry. The billing screen shows the first 100 outstanding events. Historical tombstones and provider uniqueness keys remain.
