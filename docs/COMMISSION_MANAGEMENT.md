# Commission management

## Setup

Commissions start disabled. Open **Reporting & plans**, choose beneficiary visibility and publish a plan. Use inactive plans to prepare rules. Enable commissions only after checking service coverage, representative eligibility and overlapping dates. A plan can be fixed, percentage, service-specific or progressive. A blank eligibility dimension permits every otherwise eligible member of that dimension. A selected team means active roster membership. The workspace sales eligibility function also checks active membership and service coverage.

The latest version whose effective start has arrived governs that plan. An inactive or expired governing version yields no earnings. Dates are inclusive in workspace local time. A future-dated revision leaves the prior version in force until its start. Updating requires the displayed version. Old versions and earnings are retained. Distinct matching plans produce an error and roll back closing. Resolve the overlap before retrying. A missing required value, invalid allocation or missing manual selection also blocks the transaction. An ineligible automatic beneficiary yields a recorded NO_ELIGIBLE_PLAN decision and no obligation.

Enabling the module, publishing a rule and viewing an old sale never create retrospective obligations. No retrospective run or repeat-earning option is provided. A separate opportunity is a separate lead.

## Workspace API

Prefix routes with `/api/workspaces/{wid}`. Use the session cookie and the [listed grants](REPORTING_PERMISSIONS.md).

| Method and path | Request or result |
| --- | --- |
| GET /settings/reporting | Preferences. Configurators also receive latest plan versions, workspace currency and eligible member, team, service and pipeline options. |
| PUT /settings/reporting | Submit version, sla in minutes, stale in hours, strictly increasing bands in hours, minimum ranking sample, leaderboard, enabled and own booleans. |
| POST /commission-plans | Omit id and set version to 0 to create. To revise, send id and the current version. Returns the plan ID. |
| GET /commissions/beneficiaries | Candidate membership IDs and display names for authorised closers. Eligibility is validated again against the actual opportunity and plan. |
| POST /leads/{id}/won | Existing version and qualificationSummary plus optional sale shown below. |
| POST /commissions/actions | ids array and action. See lifecycle below. |
| GET /reports/commissions | Register. Use state, plan, revision, currency and rep dimensions or metric=adjustments. |
| GET /reports/commission-groups | Summary by group=rep, team, service, period or plan. Append /csv for the full filtered export. |

Illustrative plan

```json
{
  "version":0,"name":"Progressive referrals","description":"Illustrative only",
  "active":false,"starts":"2026-12-01","ends":null,"currency":"EUR",
  "model":"TIERED","attribution":"OWNER","period":"MONTH","approval":true,
  "reopening":"REVERSE","reps":[],"teams":[],"services":[],"pipelines":[],
  "tiers":[{"first":1,"rate":100},{"first":11,"rate":150},{"first":21,"rate":250}]
}
```

- FIXED uses rate per eligible win. Twelve eligible wins at 250 earn 3,000.
- PERCENT uses final deal × rate / 100. A 20,000 deal at 5% earns 1,000 in the same currency. A missing value or incompatible percentage currency cannot be paid.
- SERVICE uses prices entries with service UUID, percentage boolean and rate. Each listed service appears once.
- TIERED uses ascending first positions starting at 1. The example pays 10 × 100 + 5 × 150 = 1,750 for 15 wins. Period is WEEK, MONTH, QUARTER or YEAR. Tier position counts prior eligible base entries in that plan, period and representative, excluding rejected and reversed entries. Adjustments never occupy a position. A reversal affects the next position. Existing calculations stay frozen. A shared tier uses the primary beneficiary's count when the owner participates, otherwise the lowest participating membership UUID in Java ordering.

Optional sale object in a Won request

```json
{
  "version":2,"qualificationSummary":"Customer confirmed scope",
  "sale":{"deal":20000,"currency":"EUR","reference":"Order 42",
    "notes":"Confirmed by customer","reason":"Joint sale",
    "shares":[{"member":"00000000-0000-0000-0000-000000000001","percent":70},
              {"member":"00000000-0000-0000-0000-000000000002","percent":30}]}
}
```

Use real membership UUIDs from the workspace. Supply shares only for SHARED. For CLOSER send closer with a single membership UUID instead. Manual selection requires COMMISSION_ATTRIBUTE and a reason. OWNER and ORIGINAL automatically use the primary owner at the close or the first recorded primary assignment. The sales actor is independent. The immutable sale records original owner, close owner, actor, active collaborators, service, pipeline, team, final amount, allocation and decision. The latest lead owner remains free to change.

Money uses BigDecimal and ISO currency fraction digits. Final values and fixed amounts must fit the unit. Percentage calculations use HALF_UP. For shared earnings the engine orders unique beneficiaries by UUID and rounds cumulative boundaries. Each share is the difference between successive rounded boundaries. Percentages must sum to exactly 100. A 70/30 split of 1,000 yields 700 and 300. Currency totals never mix.

## Lifecycle and integrity

The pipeline holds the lead lock and checks the submitted version. Sale capture, history, allocation and earnings commit together. Workspace locking serialises application of plan revisions and tier reads for concurrent closes. Uniqueness covers lead/version, base sale/beneficiary and operation/beneficiary. A repeated stale Won command returns a conflict. A duplicate adjustment request ID with the same parent, amount and reason is idempotent.

| Current state | Action | Effect |
| --- | --- | --- |
| Eligible win | Automatic | PENDING, or APPROVED if approval is waived |
| PENDING | APPROVED | Approve one or up to 100 entries atomically |
| PENDING | REJECTED | Requires reason |
| APPROVED | PAID | Requires reference and paidOn date. Records bookkeeping only. |
| APPROVED or PAID base | ADJUST | Requires a signed nonzero amount, reason and unique requestId UUID. Adds a pending adjustment. |
| Active base | REVERSED | Requires reason. Preserves evidence. Unpaid entries are reversed. Paid entries stay paid with an approved opposite adjustment. |

KEEP retains the existing commission on reopen and blocks duplicate earnings. REVERSE applies the original version's rule on manual or automatic reopen, including after commissions are switched off. Related unpaid adjustments reverse too. Paid originals retain payment history and a dated offset. A later win may earn once after reversal. No bank, tax or payroll operation occurs. Register history shows actors, times and decisions. Payment recording, adjustments and rejection are administrative decisions. No member may act on their own entries.
