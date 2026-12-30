# Reporting metrics and API

## Calendar and grain

Use the selected workspace's IANA timezone. Input dates are local calendar dates. The API converts midnight at the start and midnight after the last included date separately. The response period is half-open. This works across offset changes. Weeks begin on Monday and quarters start in January, April, July and October. Timestamps in storage are PostgreSQL instants. Dates in charts are workspace-local bucket starts.

The default period is the current calendar month. Prior values use the immediately preceding calendar period for whole months and the preceding equal number of calendar days otherwise. This compares a current period in progress to a complete previous period. The dashboard compares today's state of each cohort. It cannot reconstruct the exact inventory or overdue balance at a past midnight. Relative change is 100 × (current − previous) / previous for positive prior numeric values. A dash indicates an unavailable metric. Monetary maps have no scalar change.

The dashboard uses the same report queries as the detailed screens. Operations use the report's date basis. A task due before the selected range will be absent even if still outstanding. Widen the period to review that backlog. Report and chart pages show the active result slice. CSV includes every matching row.

## API reference

Use the existing session cookie and prefix all paths with `/api/workspaces/{wid}`. Read [access rules](REPORTING_PERMISSIONS.md) before granting exports.

| GET path | Meaning |
| --- | --- |
| `/reports/{name}` | JSON with summary, date basis, period, access scope, settings and update time. Tables add columns, rows and total. Overview returns cards only. |
| `/reports/{name}/csv` | Cursor-backed UTF-8 download using the same projection and filters. |
| `/reports/options/{field}?search=...` | Up to 50 visible values and labels for a selector. |
| `/settings/reporting` | Preferences and authorised plan editor data. See [commission API](COMMISSION_MANAGEMENT.md). |

Examples relative to the workspace prefix

```http
GET /reports/channels?period=quarter&channel=MANUAL&channel=WHATSAPP
GET /reports/leads?period=custom&from=2026-12-01&to=2026-12-31&metric=won
GET /reports/volume?interval=week&period=year
GET /reports/tasks/csv?period=month&metric=overdue
GET /reports/sales?rep={membershipId}&period=lastQuarter&sort=won&dir=desc
GET /reports/commission-groups?group=period&interval=month&period=year
```

| Parameter | Values |
| --- | --- |
| period | today, yesterday, week, lastWeek, month, lastMonth, quarter, lastQuarter, year, lastYear, custom with from and to |
| interval, scope | day, week or month. Default scope is maximum authorised access. Use mine for personal figures or team for managed queues. |
| team, owner, rep, collaborator, service, pipeline, stage | Workspace UUIDs. Owner is current primary. Collaborator is active. Representative depends on report grain. Teams use the lead queue except the register, which uses the close snapshot. |
| source, channel, marketing, campaign, campaignId, adSet, ad, form | Intake mechanism, first intake channel, marketing channel and supplied first-touch dimensions. Medium on response reports identifies the communication channel. |
| status, outcome, method | Current stable category, OPEN/WON/LOST and current assignment method. On handovers method belongs to the assignment event. |
| state, plan, revision, currency | Register status, plan UUID, version and ISO currency. Sales currency adds numeric value and commission columns in that unit when authorised. |
| page, size, sort, dir | Zero-based page, 1–100 rows, returned column name and asc or desc. Stable secondary ordering uses the projected row. |
| compare, metric, bucket | Set compare=true to include prior values. Metric selects a named subset, e.g. unassigned, awaiting, stale, overdue, unanswered or adjustments. Bucket restricts the local time bin. |

Repeat dimension parameters to select multiple values. Different dimensions intersect. Omit a field to clear it. Grouping, split, ordering and metric expressions come from server definitions. URL parameters never grant access. Avoid sharing report URLs with unauthorised people.

## Definitions by report

| Report names | Period basis and definition |
| --- | --- |
| overview, leads, channels, campaigns, volume, services, teams, losses, conversions | Creation cohort. One row per opportunity before grouping. Attribution comes from the lead, independent of later conversations. Campaign rows separate campaign, ad set, ad, form and acquisition channel. An absent ID is Unknown. Missing campaign names use Unattributed. Loss reasons are for currently lost leads. |
| outcomes | Latest current close date. A reopened opportunity is open until another close. `basis=closed` on leads selects matching details. |
| pipeline, stage-ageing, age-summary, age-bands | Creation cohort. Current distribution uses configured IDs, names and order for occupied stages. Age is elapsed time from the most recent matching transition or an untouched New lead's creation. Closed records require closed=true for ageing. Band 0 is below the first configured hour threshold. Each next band includes its lower bound. The dashboard formats the bounds. |
| stage-history, visits | Date of stage entry. Completed visits with valid IDs measure exit minus entry. Repeat visits count independently. Mean, median and longest durations exclude missing inputs. |
| progression | Creation cohort. Distinct leads reaching a stage, then a later different stage, divided by distinct leads entering the first stage. Pass target for a particular target and enteredStage for a source. view=records opens matching leads. |
| assignments | Current assignment start. basis=cohort switches to leads created during the range ever assigned to the representative. |
| sales, leaderboard | Lead creation. Lifetime participation within this cohort, grouped once per lead and membership. Assignment starts, transfers and collaborations use assignment intervals. Current counts use today's owner. Credit uses the close owner. Contacted and qualified describe progress on handled leads, independent of which person changed the stage. Replies use the sender and tasks the assignee. Ranking requires the minimum distinct assigned sample. |
| response-times, response-trend | First eligible inbound provider timestamp per lead and conversation. See below. |
| contacts | Manual leads by creation. Time to the first recorded successful representative send after creation. Off-platform calls and emails are unknown. |
| tasks, task-groups, task-trend | Task due date. Group by rep, team, type or service. Task trends show current status of each due cohort. |
| handovers, handover-groups | Assignment start. Group by recipient or actor. kind=Transfer excludes initial and collaborator grants. |
| commissions, commission-groups | Earning date. Group by rep, team, service, plan or period, always separated by currency. |

The sales drill-down tabs use `basis=cohort` to keep the same creation cohort for assignments, responses, tasks, transfers and commission entries. On acquisition reports the rep filter uses owner at close for closed leads and current owner otherwise.

### Conversion and quality

- Conversion percentage is 100 × won / eligible leads in the creation cohort. Closed win percentage is 100 × won / (won + lost). Zero denominators return null. Outcome reports omit cohort conversion. Stage progression also uses a percentage.
- New means the current NEW category. Open excludes both outcomes. Contacted means known contact-stage evidence or a measured reply. Qualified means current or recorded QUALIFIED. A direct win does not prove earlier qualification.
- Time to win uses current won timestamp minus creation in hours. Value sums and means include recorded final amounts only. Budget is separate. There is no FX conversion or spend integration.
- Responses use elapsed seconds, including nights and weekends. Only representative sends from the outbound workflow created after inbound and accepted by the provider in ACCEPTED, SENT, DELIVERED or READ qualify. External replies, failed attempts, drafts and internal notes do not qualify. Existing provider uniqueness prevents duplicate deliveries. Missing replies are excluded from all duration statistics. SLA compliance divides on-time replies by on-time replies plus breaches. Unanswered conversations breach only after the target expires.
- Completed on time includes equality with due time. Overdue means OPEN with due time before now. Completion and overdue rates use all non-cancelled tasks as denominator. Completion hours use creation to completion. Day and week queues include open tasks. Reassignment preserves the task ID.
- A transfer connects a primary interval ending as a different primary starts. Collaborators are separate. The report shows the first recorded close after that transfer. Multiple transfers can precede the same close. Distinct won/lost counts count a lead once per outcome. Duration excludes unknown history.
- Old closed leads use an effective primary interval covering the close when reliable. A later owner is never substituted. Activity without a trustworthy stage ID is excluded from affected durations. Pre-migration assignment snapshots and financial details may be unknown. No historical payable entries are inferred.
