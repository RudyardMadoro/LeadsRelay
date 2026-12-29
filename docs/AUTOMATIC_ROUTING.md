# Automatic lead routing

Automatic routing is off by default. It runs once for a new opportunity in the verified workspace, after duplicate checks, contact matching, attribution and field mapping. Routing never sends customer messages.

## Configure and test a rule

1. In [Workspace settings](WORKSPACE_CONFIGURATION.md), create teams, assign members and managers, and check service eligibility. In **General**, choose an intake queue for unmatched leads and a fallback queue for unavailable targets. Leaving either blank uses the workspace queue.
2. Open **Assignment and routing → Create rule**. Give the rule a descriptive name and priority. Priority 1 runs first. Choose **All conditions** or **Any condition**. A rule with no conditions matches every lead that reaches it, so put a catch-all last.
3. Select an action and target. Optionally override the workspace fallback for this rule.
4. In **Preview and confirm**, enter a sample lead including its service. Run the simulation. Check each condition, the first match, eligible staff, predicted target and fallback reason. The simulation treats the draft as enabled at its proposed position. **Test routing** on the list tests the saved, enabled rules.
5. Enable and save the rule. Drag rows or use the arrows to adjust priority. Once satisfied, enable automatic routing in **General**. Verify the first real decision on the lead timeline or under **History**.

For example, a property provider can match Renovations and Harare together, then rotate leads across a local team. A second rule can send Kitchen installations to a team queue. In a separate training workspace, a Cloud computing rule can send applications to Cloud admissions, followed by a campaign rule and a final admissions rotation. These are examples only.

## How a decision is made

Manual creation calls `RoutingService.intake` after saving fields and any explicit owner. WhatsApp, Messenger and Instagram call it through `InboundLeads.finish` for a new opportunity. Facebook Lead Ads calls the same method after mapping and linking the submission, so campaign, form and custom answers are available. Ambiguous matches stay in the connector’s review workflow. Existing threads, subsequent messages, reopened leads and edits do not trigger a new intake decision.

The service locks the lead and rereads the primary assignment before applying a rule. With automatic routing off, manual sales intake keeps the eligible creator assignment and other intake keeps its original queue behavior. With routing on, an explicit eligible owner takes precedence. Closed or already owned leads are protected.

The first enabled matching rule wins. Disabled and archived rules are skipped. A matching rule with an unavailable target uses its fallback immediately. Lower-priority rules do not run. If no rule matches, the default intake queue receives the lead, with a reason indicating a missing input or no match.

| Action | Result |
| --- | --- |
| Direct assignment | Assign the selected active, eligible sales member unless paused. |
| Team queue | Leave the lead unowned in the selected active team’s queue. At least one eligible member must exist. A routing pause does not block manual claiming. |
| Round-robin | Choose the next eligible, available person from a team or a selected member pool. |
| Unassigned queue | Leave the lead in the workspace queue for manual review. |

An invalid team, suspended or unavailable direct target, or empty eligible pool sends the lead to the rule’s fallback team, then the workspace fallback if the override is absent or unavailable. If neither is available, the workspace queue retains the lead. Inspect **Unassigned leads** for waiting time, last attempt, reason, channel, service and team. Claiming checks workspace and lead policy, service and team eligibility, ownership and version under a row lock.

### Conditions and simulation

`RoutingCatalog` supplies fields and permitted operators. Source distinguishes manual entry from Meta. Channel identifies WhatsApp, Facebook Lead Ads, Messenger or Instagram. Campaign ID and name are separate attribution values. Other fields include service, pipeline, city, region, country, verified connected assets, available forms and active custom fields. Only captured values can match. A campaign name cannot be inferred from a Page or ad ID.

- Text comparisons ignore case. Choice and asset values use exact matches. On multiple selections, equality and membership match any common option. Negative comparisons require no overlap.
- Numbers and dates support greater than, less than and inclusive between. Booleans use true or false. Blank or missing values satisfy only the empty check. Invalid stored values fail comparisons, including negative checks.
- A rule accepts up to 50 structured conditions. The server checks field type, operator, operand count, distinct pool members and referenced workspace records. It never interprets expressions, scripts or SQL from users.
- Preview runs the same matcher and planner in a read-only transaction. It applies applicable defaults and supports testing while automatic routing is off. Include the service to test its restrictions. Preview creates no lead, assignment, decision, notification or cursor. A rotation prediction can change before the next intake.

## Persistence, concurrency and recovery

Flyway V19 adds workspace settings, service eligibility, availability and lead reminders. V20 adds pipeline and custom field configuration. V21 adds the following routing records.

| Table | Purpose |
| --- | --- |
| `routing_rule` | Current validated definition and unique workspace priority. A workspace lock serializes edits. A stale rule version or stale ordering returns HTTP 409. |
| `routing_rule_version` | Append-only snapshot per rule revision, including priority changes. |
| `routing_rotation` | Last membership ID and committed turn count per workspace and pool. Rules rotating the same team share a cursor. A selected-member pool belongs to its rule. |
| `routing_decision` | Append-only trigger, correlation, immutable rule revision, strategy, outcome, prior and new owner or queue, explanation, reason and timestamp. A partial unique index permits one initial decision per lead. |
| `routing_retry` | One pending retry per lead with the original correlation and lead version. |

The planner inserts a missing cursor on demand, then locks it with PostgreSQL `FOR UPDATE`. It reads the current roster in ascending membership UUID order, skips ineligible, inactive and paused members, selects the first eligible ID after the cursor and wraps at the end. This works when a previous member leaves or a pause expires. Pool state survives restarts and is shared across application instances.

Assignment, in-app owner notification, activity, decision and cursor advancement share a transaction. A failed write rolls back to a savepoint. No turn is consumed for fallback, duplicate intake, rollback or retaining the same owner. Provider deduplication and manual idempotency keys protect creation. The lead lock and prior-decision check also guard against processing the same lead twice.

For a processing failure, the captured lead stays unassigned with a failure reason. The worker retries after 30, 60 and 120 seconds, using current rules. It claims due rows with `SKIP LOCKED` and discards stale retries if the lead version changed, the lead closed or an owner took over. The job shares `WEBHOOK_WORKER_ENABLED` and `WEBHOOK_POLL_MS` with webhook processing. If workers are disabled, retries wait. After the last failed attempt, inspect the queue and assign manually or explicitly reroute. An unavailable target is a completed fallback decision and does not schedule retries.

### Handover and history

Explicit rerouting requires an open lead, automatic routing enabled, lead access, a current version, confirmation and a reason. It can move an owned lead into an unassigned queue. A scoped manager must also manage the destination. Existing conversations, notes, timeline and other collaborators remain attached. A former primary owner loses that grant. Tasks keep their assignees and may be flagged for reassignment when access changes. Use the ordinary transfer action to choose a specific successor, retain the prior owner as a collaborator or reassign selected tasks.

The timeline stores the original explanation, including the rule name and revision, so later edits cannot rewrite the decision. **Versions** shows saved revisions. **History** lists the latest 100 visible decisions, excluding disabled routing. Disabled intake records remain in the database without adding a sales timeline event. The administrative configuration audit requires `VIEW_AUDIT`.

## API and access

Use the existing authenticated session and prefix each path with `/api/workspaces/{wid}`. The server verifies active membership and record access. Workspace administrators receive routing configuration and preview rights by default. Sales permissions remain separate. Managers have default availability and reroute rights within their scope. Ordinary representatives cannot edit rules by default.

| Endpoint | Grant and request |
| --- | --- |
| `GET /routing/fields`, `GET /routing/rules` | `MANAGE_ROUTING` or `PREVIEW_ROUTING`. Returns typed field choices or ordered non-archived rules. |
| `POST /routing/rules` | `MANAGE_ROUTING`. Send a rule object. Omit ID for creation or duplication. Include ID and version to edit, disable or archive. |
| `GET /routing/rules/{id}/versions` | `MANAGE_ROUTING`. Returns revisions newest first. |
| `POST /routing/order` | `MANAGE_ROUTING`. Send the complete ordered array of objects with `id` and `version`. |
| `POST /routing/preview` | `PREVIEW_ROUTING`. Send `input` keyed by field and an optional `draft` rule. |
| `POST /leads/{id}/reroute` | `REROUTE_LEADS`, `MANAGE_SALES` and `VIEW_SALES_DATA`. Send `version`, `confirmed: true` and a nonblank `reason` up to 1,000 characters. |
| `GET /routing/history` | `VIEW_ROUTING_HISTORY` and `VIEW_SALES_DATA`. Limited to accessible leads. |
| `GET /queues/unassigned` | `VIEW_SALES_DATA` and queue visibility. Filters include `search`, `serviceId`, `teamId`, `workspaceQueue`, `channel`, `waitingMinutes` and `reason`. |

This preview request tests a first-priority manual review rule without enabling it.

```json
{
  "input": { "source": "META", "channel": "WHATSAPP", "city": "Harare" },
  "draft": {
    "name": "Local review",
    "priority": 1,
    "mode": "ALL",
    "conditions": [
      { "field": "city", "operator": "EQUALS", "values": ["Harare"] }
    ],
    "strategy": "UNASSIGNED",
    "enabled": false
  }
}
```

Use `membershipId` for `DIRECT`, `teamId` for `TEAM_QUEUE` and either `teamId` or a distinct membership ID array in `pool` for `ROUND_ROBIN`. The optional `fallbackTeamId` overrides the workspace fallback. Use IDs returned by this workspace’s APIs. Custom condition keys have the form `custom:<field-id>`.

## Verification and rollback

With Java 21 and Docker running, run the focused suite in `backend` with `.\mvnw.cmd "-Dtest=RoutingRulesTests,RoutingIntegrationTests,WorkspaceSettingsIntegrationTests" test`. The concurrency test creates 90 opportunities across two Spring application contexts sharing PostgreSQL, checks 30 assignments per person, replays all 90 and opens a fresh context to verify the next turn. Run `.\mvnw.cmd verify` for the signed provider fixtures and upgrade tests. Run `npm test` in `frontend` for Angular coverage.

- [ ] Preview a rule twice and confirm no lead, notification or rotating turn was created.
- [ ] Use overlapping rules, pause the first target and confirm fallback wins over a lower-priority match.
- [ ] Create four eligible enquiries for a three-member rotation. Confirm the fourth returns to the first member. Replay a fixture and verify the turn count stays fixed.
- [ ] Check a second workspace cannot select the first workspace’s team, representative or service.
- [ ] Edit a rule, inspect the old explanation, then reroute with confirmation and verify task ownership, retained history and access.

For an operational rollback, switch off automatic routing in **General**. Existing assignments and history remain. Back up PostgreSQL before applying V19–V21. A binary downgrade needs a compatible database snapshot or a reviewed forward migration. Preserve post-upgrade business records and avoid deleting cursor or decision rows to force replay.
