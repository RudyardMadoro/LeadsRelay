# Reporting permissions

All calls authenticate an active membership in the workspace in the path. The UI uses the same grants for navigation. Report scope is enforced before aggregation, pagination, record selection and CSV generation. Delegation uses Users and roles or Invitations. The existing reporting viewer can receive the required finance grants without adding a new role.

| Grant | Authority |
| --- | --- |
| REPORT_OWN | Personal reporting and dashboard |
| REPORT_TEAM | Managed active team queues, or personal scope |
| REPORT_WORKSPACE | Workspace reporting. CRM access is checked separately. |
| VIEW_REPORTS | Existing grant retained. Alone it falls back to own scope. |
| VIEW_SALES_DATA | Required for underlying CRM rows. The existing assignment and team policy also applies. |
| VIEW_FINANCIALS | Deal amounts, references and financial sales measures |
| VIEW_LEADERBOARD | Rankings. Peer visibility for individual representatives also requires the workspace switch. |
| EXPORT_DATA | Report CSV. Financial columns additionally need EXPORT_FINANCIALS. |
| COMMISSION_OWN | Beneficiary entries if personal visibility is enabled |
| COMMISSION_TEAM | Entries in managed teams recorded at close |
| COMMISSION_ALL | All workspace entries |
| COMMISSION_CONFIGURE | Plan publication, enabling commissions and changing beneficiary visibility |
| COMMISSION_ATTRIBUTE | Manual closer or split on an authorised Won transition, with a reason |
| COMMISSION_APPROVE, COMMISSION_REJECT | Respective decisions on pending entries |
| COMMISSION_PAY, COMMISSION_ADJUST | Record payment, or create adjustments and reversals respectively |
| COMMISSION_EXPORT | Commission CSV and sales commission columns. Also requires EXPORT_DATA and EXPORT_FINANCIALS. |
| MANAGE_REPORTS | Ageing boundaries, stale threshold, SLA and leaderboard preferences |

Workspace administrators receive reporting, financial, commission and export administration. Existing CRM grants are still required to open individual leads. Sales managers receive team reports, leaderboard access and own commissions. Representatives receive own reports and own commissions. Reporting viewers get workspace aggregates. A manager without managed queues cannot fall back to workspace totals. Delegating REPORT_WORKSPACE or COMMISSION_ALL deliberately broadens that boundary.

Historical attribution can exceed current lead access. A transferred lead can count toward a representative's figures even when its title, task and conversation rows are withheld. Financial registers use the commission grant and opportunity reference. A beneficiary cannot approve, reject, pay, reverse or adjust their own entry even with a delegated action grant. Actions require team or all visibility alongside the corresponding grant. The module is disabled initially.

## Downloads

One cursor streams the complete filtered query in blocks of 500 rows inside a transaction. Responses use no-store, dated attachment filenames, UTF-8 with a BOM, quoted fields, escaped quotes, CRLF records and ISO timestamps. Text beginning with formula markers after whitespace or control characters is prefixed with an apostrophe. Numeric negative amounts retain their sign. No message bodies, login secrets, provider credentials, raw attribution payloads, phone numbers or contact emails are selected.

The database table `report_export` records workspace, actor, report, effective scope, range, filter metadata, timestamps, count and completion status. Free text values are omitted or redacted. STARTED without completion may indicate termination of a worker. COMPLETED means the server wrote the response. The audit cannot prove a user saved a file. Downloads are synchronous and no reusable public URLs are issued.
