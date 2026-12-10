# Phase 3 progress — contacts, leads and manual intake

Last updated: 10 December 2026 (Africa/Johannesburg).

## Implemented

- Workspace-scoped contacts, reusable services and distinct lead opportunities with composite foreign keys that prevent cross-workspace references.
- Transactional manual intake for a new or existing contact. The server fixes intake source to `MANUAL`; optional marketing channel and campaign attribution are stored separately.
- Preserved display email/phone values plus normalized matching values. Duplicate review can return separate email and phone candidates and never merges automatically.
- Related-opportunity review, request idempotency, inactive-service history, append-only creation/service audit events, lead detail and deterministic paginated search.
- Combinable title/contact, service, intake-source, campaign and status filters, all scoped behind Phase 2 active-membership and `VIEW_SALES_DATA` checks.
- Angular create, duplicate-review, list/filter, detail and service-catalogue workflows with loading, error and double-submit protection.

## Verification

- `backend\mvnw.cmd --batch-mode clean verify`: passed, 7 tests, 0 failures. Fresh PostgreSQL 17.7 databases migrated through V1, V2 and V3. The Phase 2 integration tests remained green.
- `frontend\npm run lint`: passed.
- `frontend\npm test`: passed, 1 ChromeHeadless test.
- `frontend\npm run build`: passed, production bundle generated.

The Phase 3 integration suite covers new-contact intake and search, repeat opportunities for one contact/service, transactional rollback, normalized/conflicting duplicate suggestions, independent manual-source/Facebook campaign filtering, idempotency, inactive services and workspace isolation. Phase 2 covers suspension and session-time membership rechecks.

## Design boundary and follow-up

- Initial status is `NEW`, matching the requirements' default pipeline entry. Pipeline transitions and assignment visibility are later phases; until assignments exist, authorized record access is workspace-scoped through `VIEW_SALES_DATA`.
- Phone normalization removes presentation punctuation and preserves a leading international `+`. It deliberately does not infer a country for ambiguous local numbers because workspaces do not yet store country context.
- `META` is reserved in the intake-source enum for future ingestion, but no provider integration or webhook was added.
- A workspace administrator still needs an explicit sales permission grant to access sales records, preserving Phase 2's rule that administration alone does not grant customer-data access.
