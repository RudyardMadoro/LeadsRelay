# Phase 6 progress — notes, tasks and reminders

Last updated: 10 December 2026 (Africa/Johannesburg).

## Delivered

- **TASK-01, IAM-02, IAM-03, LEAD-02:** internal-only notes with retained author labels, edit/redaction state, audit records, and lead activity entries. Notes use lead access grants and never enter an outbound-message path.
- **TASK-02, LEAD-02:** multiple follow-up tasks with type, priority, workspace-local due-time input, UTC storage, assignee, open/completed/cancelled history, completion actor/time, derived overdue state, My Tasks, and lead links/actions.
- **TASK-03:** persistent assignment, 24-hour upcoming, and overdue in-app reminders. A database uniqueness key makes processing retry/concurrency safe; status, access, assignee, and schedule are rechecked. Reschedule, reassignment, completion, cancellation, and lost access invalidate or suppress obsolete reminders.
- **OWN-02:** transfer payloads can explicitly reassign selected open tasks and validate each task version. Stale task selections fail the transaction. Eligible task owners remain unchanged by default; tasks whose assignee loses access are flagged and reminders are suppressed.
- Server-side workspace, active-membership, lead-access, and mutation checks apply to task, note, reminder, direct-link, and transfer paths.

## Assumptions

- The workspace timezone defaults to `Africa/Johannesburg` for existing workspaces and can be changed in the database until workspace-settings UI is implemented.
- The default upcoming reminder threshold is 24 hours. This is documented in migration V6 and can become workspace configuration under CFG-03.
- Existing note policy did not exist before Phase 6. Authors may edit/redact their own note; members with `MANAGE_SALES` may do so for governance. Redaction retains attribution and lifecycle evidence but removes note content.

## Verification evidence

- Fresh PostgreSQL 17.7 migration through V6: verified by Testcontainers.
- `backend\\mvnw.cmd --batch-mode clean verify`: passed, 16 tests, 0 failures; fresh PostgreSQL 17.7 databases migrated through V6.
- Focused integration coverage: internal-note continuity, reminder deduplication, reschedule/completion suppression, stale-transfer rollback, ineligible-assignee flagging, reminder suppression, and revoked direct access.
- `frontend\\npm run lint`: passed.
- `frontend\\npm run build`: passed.
- `frontend\\npm test -- --no-progress`: passed, 3 tests.

No customer messaging table or integration is created or invoked by Phase 6.
