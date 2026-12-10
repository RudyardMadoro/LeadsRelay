# Phase 7 progress — shared inbox and integration foundation

Implemented on 10 December 2026.

- Flyway V7 adds asset-scoped connections, channel identities, conversations, messages, per-member read state, verified receipts, independently processed items, replay audit, and supporting indexes and constraints.
- The signed fixture callback verifies HMAC over raw bytes, commits recovery data before returning `202`, routes mixed assets independently, deduplicates at receipt and message boundaries, and processes through a restart-safe database worker with bounded retry and quarantine.
- Inbox APIs provide Unassigned, Assigned to me, and Team projections, stable message pagination, independent unread cursors, explicit ambiguous-link reconciliation, connection health, failure inspection, and audited replay. Existing lead assignment access is rechecked for every operation.
- The Angular shared inbox shows customer messages separately from internal notes, linked lead ownership/stage/collaborators, outstanding tasks, unsupported attachment placeholders, attribution, unread state, and connection health.
- Live Meta onboarding, outbound messaging, templates, and live credentials remain in their roadmap phases. The fixture can label a conversation as WhatsApp while preserving Facebook ad attribution, but is not a Meta protocol emulator.

Verification: targeted Testcontainers fixture ingestion test passes; Phase 1–6 backend regression and frontend lint/test/build commands are listed in the completion report.
