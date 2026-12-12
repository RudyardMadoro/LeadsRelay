# Phase 4 progress — sales pipeline and activity history

Last updated: 10 December 2026 (Africa/Johannesburg).

## Implemented

- Stable default workflow identifiers: `NEW`, `CONTACTED`, `QUALIFIED`, `PROPOSAL_SENT`, `WON`, and `LOST`. The server owns labels, ordering, transition adjacency, terminal-state rules, and qualification gates in one workflow definition.
- Transactional commands for open-stage movement, Won, Lost, and reopen. Every accepted command increments an optimistic version and appends one sales activity event in the same transaction; stale, invalid, and no-op commands append nothing.
- Qualification requires the selected service already present on every lead plus a nonblank qualification summary before Qualified, Proposal sent, or Won. Lost requires a reason. Reopen requires a reason and restores the last open stage.
- Closure metadata records outcome, close time, and actor. Reopening clears current closure state while immutable timeline details retain earlier outcomes and reasons.
- A workspace- and lead-scoped activity timeline stores retained actor labels, stable newest-first ordering, and pagination separately from administrative audit events.
- Lead detail exposes contact, selected service, current stage/outcome, intake source, campaign attribution, qualification, workflow actions, and activity. The pipeline groups filtered cards and counts across open and terminal stages.
- Existing Phase 3 search, service, source, campaign, and status filters remain available. All detail, list, pipeline, count, activity, and command paths use the existing active-membership and sales-data permission boundary.

## Migration and backfill

Phase 3 had only one status, `NEW`. Migration V4 recreates the enum with the complete Phase 4 identifiers, so every existing lead remains `NEW` without changing its business meaning. New leads continue to enter `NEW` through the existing intake transaction and now receive a `LEAD_CREATED` sales event. Migrated leads receive no fabricated historical activity.

## Verification

- `backend\mvnw.cmd --batch-mode clean verify`: passed, 11 tests, 0 failures; fresh PostgreSQL 17.7 databases migrated through V4.
- `frontend\npm run lint`: passed.
- `frontend\npm test -- --no-progress`: passed.
- `frontend\npm run build`: passed.

Integration coverage includes initial stage/backfill semantics, direct qualification and Won bypass attempts, valid transitions, Lost reason, reopen restoration and retained history, optimistic stale rejection, no-op event suppression, pipeline filters/counts, timeline ordering, and workspace isolation. Assignment-specific handover coverage remains in the assignment phase because the repository has no lead assignment mechanism yet.
