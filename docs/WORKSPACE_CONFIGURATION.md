# Workspace configuration

Start in **Workspace settings** in the active workspace. Check the workspace name before saving. The server validates the session, workspace, grants and referenced records on each request. Use [Automatic lead routing](AUTOMATIC_ROUTING.md) for the rule builder, simulation, queue filters, recovery and decision history.

## First setup

1. Under **General**, set the business name, IANA timezone and three-letter currency. Choose the default pipeline and whether users may claim eligible leads manually. The application stores instants and uses the workspace zone to display times. A timezone or currency preference change does not shift historical instants or convert recorded amounts.
2. Under **Teams and members**, use the existing Users, Teams and Invitations screens. Add representatives to the roster and assign managers to their teams. Removing someone from the roster changes future eligibility. Check their existing leads and tasks separately.
3. In **Services**, enter a name, description and optional default pipeline. Leaving both coverage lists empty allows all otherwise eligible sales members. If populated, the service accepts members of the selected teams and individually selected members. Assignment to a specific team still requires membership of that team. Review counts for leads, routing rules, form mappings and fields before deactivating a service. Its historical references survive deactivation.
4. Configure [fields](#lead-fields) and [pipelines](#pipelines-and-stages). Set the default intake queue for unmatched leads and the fallback queue for unavailable targets. Each can use an existing team or the workspace queue. The workspace reopening options are review, keep closed or reopen. A pipeline can override the workspace choice.
5. Review availability, communication channels and escalation recipients. Configure and simulate routing before enabling it in General. Saving settings or switching on routing does not reassign the backlog.

Migration keeps each workspace's timezone, seeds Sales as the default pipeline, sets currency to USD, leaves both queues at workspace level and enables manual claiming. Automatic routing starts off, reopening defaults to review and no escalation thresholds are installed. All four channel switches start on. Each channel still needs its normal verified connection.

## Permissions

| Role | Default Phase 13 access |
| --- | --- |
| Workspace administrator | All nine new grants listed below. User, team, invitation and audit management continue to use the existing grants. Sales data access is separate. |
| Sales manager | `VIEW_SETTINGS`, `MANAGE_AVAILABILITY`, `REROUTE_LEADS` and `VIEW_ROUTING_HISTORY` within the relevant team and lead scope. |
| Sales representative | `VIEW_ROUTING_HISTORY` for accessible leads. No default settings management. |
| Reporting viewer | No additional grants. |

The other five grants are `MANAGE_CONFIGURATION` for general settings, services, policies and channels, `MANAGE_FIELDS`, `MANAGE_PIPELINES`, `MANAGE_ROUTING` and `PREVIEW_ROUTING`. Granting a settings management or preview permission also provides `VIEW_SETTINGS`. Use **Users** for delegated access. Configuration history requires `VIEW_AUDIT`. Sales history additionally requires `VIEW_SALES_DATA`. Explicit rerouting requires both `VIEW_SALES_DATA` and `MANAGE_SALES` along with the reroute grant and access to the lead and destination. A default administrator may need sales grants for these checks.

## Representative availability

Select a representative or sales manager. Choose a pause with an optional reason and an optional future end time in the business timezone. An open-ended pause lasts until restored. A timed pause stops excluding the person when it expires, including between worker runs. Administrators can manage sales members across the workspace. Other authorised managers can change availability only for members of teams they manage.

A pause excludes the person from new automatic assignments. It preserves existing leads, conversations, tasks and access. Manual actions still follow the ordinary sales rules. Account suspension has separate access and ownership consequences. The reason is visible to authorised availability managers and omitted from the configuration audit.

## Reminders and escalations

Add one policy per threshold in **Reminders and escalations**. For example, notify managers after 15 minutes unassigned, the owner after 30 minutes without a response and managers after 60 minutes without a response. Enable the desired rows and save. These examples are optional.

- **Unassigned** measures the current interval without a primary owner. Assignment ends that interval. Choose a manager group or a named member with queue access.
- **First response** measures from the earliest inbound message, or lead creation when there is none. The qualifying response is a human-authored outbound send accepted by the provider at or after that time. A queued attempt, failed send, delivery receipt or read receipt cannot satisfy the policy. Responses outside LeadsRelay are invisible to this check.
- A team filter uses the lead's queue team. Leave it blank to include leads without a team. The managers option targets managers of the active queue team and workspace administrators with sales visibility. Choose a recipient who can see the lead. A notification never grants lead access.
- The existing reminder job processes open leads. A unique key covers the workspace, lead, recipient, policy revision and episode. This suppresses duplicates across workers. A changed policy is evaluated against elapsed time using its new revision. Unrelated saves keep the previous revision. Read-time checks suppress obsolete alerts after assignment, closure, response or access changes. Existing task reminders continue separately.

## Communication channels and history

**Communication channels** controls WhatsApp, Messenger, Instagram and Facebook Lead Ads processing. Disable a channel to pause new intake processing without disconnecting the asset. Signed events can remain queued. Status, consent and deletion handling can still reconcile existing records. New sends are blocked and pending sends can resume after re-enabling, subject to the normal connector checks. Review pending work before resuming. Routing and escalation never initiate customer messages.

**Configuration history** shows changes with the affected object, actor, time, version and before/after values. Team administration continues to use the existing audit trail. Find a decision about an individual lead in its activity timeline. Rule versions and the routing history are covered in the [routing guide](AUTOMATIC_ROUTING.md#handover-and-history).

## Settings API

The following paths use `/api/workspaces/{wid}`. The session response at `GET /api/auth/me` includes the workspace timezone. Use IDs from the active workspace. A stale version returns HTTP 409. Reload and reconcile the changes before resubmitting.

| Method and path | Contract |
| --- | --- |
| `GET /settings` | General settings and version, reminders, teams, visible sales members, active pipelines and services, and supported timezones. |
| `POST /settings` | Submit `version`, `name`, `timezone`, `currency`, `defaultPipelineId`, nullable `intakeTeamId` and `fallbackTeamId`, `automaticRouting`, `manualClaiming`, `reopenPolicy`, `enabledChannels` and the full `reminders` list. Returns refreshed settings. |
| `GET /settings/services`, `POST /settings/services` | Read the catalogue and dependency counts or save one item with `name`, `description`, `active`, `defaultPipelineId`, `teamIds`, `memberIds` and `version`. Omit `id` on creation and use version zero. Existing sales shortcuts use the same catalogue. |
| `POST /settings/availability` | Send the membership `id`, availability `version`, `paused`, nullable ISO instant `until` and optional `reason` of up to 500 characters. |
| `GET /settings/history?offset=0` | Up to 100 configuration audit records, newest first. Increase the offset to read older records. |
| `GET /teams`, `POST /teams/{id}/assignments`, `DELETE /teams/{id}/assignments/{member}?manager=false` | View teams, add an assignment or remove roster membership. Use `manager=true` for the management relationship. Roster details require member visibility. |
| `GET /assignments/eligible` | Scope candidate searches with `serviceId`, `leadId` and `search` as appropriate. |
| `GET /reminders` | Existing in-app list includes lead assignment alerts and policy reminders alongside follow-up tasks. |

Use `REVIEW`, `REOPEN` or `KEEP_CLOSED` for reopening and a subset of `WHATSAPP`, `FACEBOOK_MESSENGER`, `INSTAGRAM` and `FACEBOOK_LEAD_ADS` for channels. Each of up to 100 reminder rows has a stable client-generated UUID `id`, `kind` of `UNASSIGNED` or `FIRST_RESPONSE`, `minutes` from 1 to 525600, `enabled`, optional `teamId` and `recipient` of `MANAGERS`, `MEMBER` or `OWNER`. Supply `memberId` only for `MEMBER`. An unassigned policy cannot target `OWNER`. Omitting a saved row from the list removes that policy.

## Lead fields

In **Workspace settings → Custom fields**, choose a label and a permanent key beginning with a letter. Keys allow letters, numbers, hyphens and underscores, up to 80 characters. Names such as `property_location` and `preferred_start_date` work across label changes. Field IDs connect saved values to definitions, Facebook mappings, stage requirements and routing rules.

1. Choose single-line text, multiline text, a number, date, yes/no, single choice or multiple choice. Existing decimal, currency, phone and email field types are supported too.
2. Set help text, order, an optional default and any length limit or numeric range. Supply distinct options for choice fields. A boolean value of **No** and a numeric value of zero count as answers.
3. Leave services empty to make a field apply across services. Select **Required** to enforce the field when saving leads. Select stages to narrow that requirement. Users may enter information for later stages early. A stage can separately require an optional field for its applicable services.
4. Save, open **New lead** for the relevant service and confirm the field appears. To map a form answer, choose the same field in the [Facebook form mapping editor](FACEBOOK_FORM_MAPPING.md).
5. To retire a field, remove active routing, pipeline and Facebook form dependencies first. Archive it to hide it from new entry while preserving historical answers. Field type changes are blocked once answers exist.

Defaults are applied at capture. Changing a default never rewrites existing leads. New inbound opportunities retain their original mapped answers. Missing or invalid business fields are flagged for review on the lead and can be corrected on the detail screen. A required field at a later stage blocks entry to that stage until the value is supplied. A provider-specific identity or mapping failure remains subject to that integration’s review workflow.

## Pipelines and stages

The original **Sales** pipeline starts at New and supports Contacted, Qualified, Proposal sent, Won and Lost. For a training business, duplicate Sales and rename Proposal sent to Offer sent. For a property business, add a Site visit stage, choose its reporting category and set transitions both into and out of it. Configure required fields, a qualification summary where needed, and any fixed list of loss reasons. An empty list allows a free-text reason.

- An active pipeline has one New, Won and Lost stage. Every open stage must be reachable from New and offer a path to a terminal outcome. Closed stages use the reopening policy. Stage order controls presentation independently of permitted moves.
- Renaming preserves the reporting category and stage ID. To change the category, add a new stage and retire the old one. When retiring a stage with open leads, choose an active open replacement. Adjust transitions that point to the old stage. The change and all affected open leads move together, with a separate timeline event for each move. A missing qualification summary or mandatory answer at the replacement stage can block the change.
- A closed lead keeps its outcome and original history. If its former open stage retires, its next reopening uses the mapped destination or New when no mapping is needed. Reopening records a reason. Each pipeline can inherit the workspace policy or override it. Automatic reopening falls back to review if the lead cannot satisfy the destination requirements.
- Set a workspace default in General or assign a different default to a service. Manual creation can select another active pipeline. The server resolves service then workspace defaults when no explicit selection is supplied. Changes affect new leads. Existing leads remain on their stored pipeline.
- Before archiving a pipeline, change any workspace and service defaults, remove active routing references and resolve open leads. Reactivate an archived pipeline before reopening its closed leads.

## Lead configuration API

Paths below are relative to `/api/workspaces/{wid}`. Use the existing authenticated session. The backend checks workspace membership, role grants and record access.

| Method and path | Contract |
| --- | --- |
| `GET /settings/lead-schema` | Returns `defaultPipelineId`, `services`, `fields` and `pipelines` including ordered stages. Requires settings or sales access. |
| `POST /settings/fields` | Requires `MANAGE_FIELDS`. Submit one definition. Omit the ID on creation. Send the returned ID, stable key and version for edits or archival. |
| `POST /settings/pipelines` | Requires `MANAGE_PIPELINES`. Submit a name, policy, loss reasons and ordered stages. Send the stored ID and version on edit. Set `mappings` to an object keyed by retiring stage IDs with replacement stage IDs as values. Omit the pipeline ID to duplicate a definition. New stages and transitions receive fresh IDs on duplication. |
| `POST /leads` | Supports `pipelineId`, `ownerMembershipId`, `customValues` keyed by field ID, and optional `city`, `region`, `country` on new contacts. |
| `POST /leads/{id}/fields` | Submit `version` and typed `customValues`. Omitted fields retain their values. Send null to clear an optional field. Returns the updated lead. |
| `GET /leads`, `GET /pipeline` | Filter by `pipelineId`, `stageId`, `customFieldId` and case-insensitive `customValue`. General search also includes custom answers. |
| `GET /leads/{id}` | Includes `pipelineId`, `stageId`, `stageName`, `customFields`, `missingFields` and `reviewRequired`. |
| `POST /leads/{id}/stage` | Submit the target stage ID as `stage`, current `version` and optional `qualificationSummary`. A legacy category is accepted only if unambiguous. The separate `/won`, `/lost` and `/reopen` actions also apply pipeline requirements. |

Field and pipeline writes return the refreshed schema. A conflicting version returns HTTP 409. Reload the latest definition before retrying. Neither the configuration audit nor the field-edit timeline event includes customer answers.

## Migration and acceptance checks for leads

Flyway V20 extends the V12 field definitions and keeps the original values and Facebook field references. It seeds a default sales pipeline per existing workspace, maps current and last open statuses to stages and installs defaults for future workspaces and intake. Composite keys enforce workspace, pipeline, stage and reporting-category consistency. Existing timeline events retain their original content. New captures and transitions snapshot the stage label and identifier. Back up the database before migration. Rolling back application code that writes only legacy status categories requires restoring the matching database snapshot or a reviewed compatibility migration.

Run `./mvnw -Dtest=PipelineConfigurationIntegrationTests,LeadServiceIntegrationTests,FacebookMappingIntegrationTests,MigrationCompatibilityTests test` in `backend` with Docker running. On Windows use `.\mvnw.cmd`.

For manual acceptance, create a required date at qualification, capture a fixture without it, confirm the opportunity is retained, and try qualifying from both the board and detail. Enter the date and repeat. Rename the field, inspect the retained answer, retire the occupied stage with an explicit replacement and inspect both labels on the timeline. Repeat in another workspace and check that the first workspace's options are absent.

