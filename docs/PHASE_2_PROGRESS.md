# Phase 2 progress — workspaces, users and access control

Last updated: 11 December 2026 (Africa/Johannesburg).

## Status and requirements

| Area | Status | Requirements / evidence |
|---|---|---|
| Authentication and identity | Implemented | IAM-01, IAM-02, NFR-01: Argon2id login, opaque hashed sessions, logout, expiry, current-user endpoint and server-side membership recheck. |
| Workspace provisioning | Implemented | Operator-secret bootstrap creates workspace and first admin atomically; public registration is absent. One identity can bootstrap/join multiple workspaces. |
| Memberships, roles and teams | Implemented | IAM-01, IAM-02, CFG-01: unique memberships, composite workspace foreign keys, effective permissions, managed-team links, archive semantics, suspension/reactivation and serialized last-admin protection. |
| Invitations | Implemented with development delivery | Expiring single-use hashed tokens, exact verified-email match, resend/revoke, role/team validation and transactional acceptance. API response is the development mail sink; production email delivery is not configured. |
| Workspace audit | Implemented | IAM-04: transactional append-only events, scoped reads, actor/time/entity/changes/reason and sensitive-value exclusion. |
| Angular workflows | Implemented | Sign-in/out, active workspace switch, member suspension/reactivation, team create/archive, invitation issue/accept and audit viewing; stale workspace responses are ignored and caches cleared. |
| Lead/media/export/job authorization | Contract documented, deferred | IAM-03, NFR-01, AT-01 portions for modules not present in Phase 1. No lead, task, search, media, export, notification or background-job paths exist yet. |

## Verification results

Commands run from the repository on 10 December 2026:

| Command | Actual result |
|---|---|
| `backend\\mvnw.cmd --batch-mode clean verify` with `JAVA_HOME=C:\\Program Files\\Java\\jdk-21.0.10` | Passed; 3 tests, 0 failures. Testcontainers PostgreSQL 17.7 applied V1 then V2 and reported no pending migration. |
| `frontend\\npm run lint` | Passed after Phase 2 changes. Node 23.5 emitted the expected non-LTS warning. |
| `frontend\\npm test` | Passed; 1 Karma/ChromeHeadless test. |
| `frontend\\npm run build` | Passed; production bundle 216.75 kB initial. |
| `frontend\\npm audit --omit=dev` | Passed; 0 production vulnerabilities. Full development-tree audit reports 30 transitive findings (26 moderate, 3 high, 1 critical) requiring separate dependency review. |

The integration fixture creates two workspaces for one identity plus additional role identities. It verifies login/session use, workspace switching, hidden cross-workspace access, invitation expiry/revocation/resend/email mismatch, concurrent single-use acceptance, denied privilege escalation, suspension during an existing session, continued access to another workspace, reactivation, audit events, logout and last-admin protection. Database uniqueness and transactional workspace row locks enforce the administrative invariant; a dedicated parallel last-admin contention test remains a follow-up.

## Local verification

1. Copy `.env.example` to `.env`, set a strong `BOOTSTRAP_SECRET`, start PostgreSQL, and start the backend with JDK 21 as documented in the README. `JAVA_HOME` must identify the JDK installation directory, not its `bin` child.
2. Confirm `/actuator/health` reports the application and database `UP`, then call `POST /api/bootstrap` using `X-Bootstrap-Secret` and create the first workspace administrator with a password of at least 12 characters. Ignore Spring's generated development password; it is not a LeadsRelay login.
3. Run `npm start` in `frontend`, open `http://localhost:4200`, and sign in with the exact email and password supplied to bootstrap. Select the workspace, create a team and issue an invitation.
4. Create the invited verified identity through the operator bootstrap (it may own a separate test workspace), sign in as that identity, paste the development token and accept it.
5. Suspend that new membership from the admin session. Its next request to that workspace is denied, while its other workspace remains available. Reactivate deliberately and inspect the audit tab.

## Decisions, blockers and follow-up

- The repository had no Phase 1 authentication decision. Phase 2 selects Argon2id credentials and revocable opaque sessions; rationale and lifecycle are in `docs/phase-02-iam.md`.
- `BOOTSTRAP_SECRET=local-bootstrap-only` and insecure cookies are local defaults only. Production must inject a strong secret, set `SESSION_COOKIE_SECURE=true`, use TLS and connect real email delivery.
- Phase 1 contains no lead, assignment, task, reporting, search, export, media, notification or job code. Their authorization contract is documented, but implementation and their AT-01 scenarios belong to their roadmap phases.
- UI role editing, team-member/manager assignment and invitation resend/revoke are API-complete but not yet surfaced in the compact Phase 2 UI.
- The supplied requirements document contains an older six-phase outline. This implementation follows the user-specified current 15-phase numbering and treats this work as Phase 2 without rewriting historical requirements.
