# Phase 2 identity and access design

## Authentication lifecycle

LeadsRelay uses server-managed opaque sessions. Passwords are Argon2id hashes. A successful login places a 256-bit random token in an HttpOnly, SameSite=Lax cookie; only its SHA-256 hash is stored. Sessions expire after 12 hours by default (`SESSION_HOURS`) and logout revokes the server record. Production must set `SESSION_COOKIE_SECURE=true`, terminate TLS at the application boundary and replace the local bootstrap secret.

Every protected request resolves the session and then reloads the requested workspace membership. Workspace IDs sent by clients are requested context, never authority. Suspension or membership revocation therefore blocks the next request without waiting for session expiry while other active workspace memberships continue to work. Inaccessible cross-workspace objects return the same `404 NOT_FOUND` response as missing objects.

## Local first-login provisioning

Public self-registration is absent. On a fresh database, an operator must call `POST /api/bootstrap` with the configured `X-Bootstrap-Secret` to create a workspace and its first verified administrator atomically. The password must contain 12 to 200 characters. The administrator then signs into the Angular frontend with the exact email and password supplied to bootstrap; a successful `POST /api/auth/login` creates the normal opaque session cookie.

Spring Boot may print `Using generated security password` during local startup because its development user-details auto-configuration is present. That value is not part of the LeadsRelay identity model and cannot replace the bootstrapped application credential. Local operators should ignore it and follow the bootstrap procedure in the root README.

## Default permission matrix

All unspecified capabilities default to denied. Explicit delegated permissions may add capability, but a non-admin grantor cannot grant a role or permission beyond their own authority.

| Role | Built-in effective permissions | Record scope contract |
|---|---|---|
| Workspace admin | `MANAGE_USERS`, `MANAGE_TEAMS`, `MANAGE_INVITATIONS`, `VIEW_AUDIT` | Sales/audit data requires the applicable permission; IAM audit is included for administration. |
| Sales manager | `VIEW_SALES_DATA`, `MANAGE_SALES`, `VIEW_REPORTS` | Managed active teams and their unassigned queues only. |
| Sales representative | `VIEW_SALES_DATA` | Active lead assignment or another explicit current grant only. |
| Reporting viewer | `VIEW_REPORTS` | Permitted aggregates only; no record-level leads or export without grants. |

Archived teams keep foreign-key and audit history but are excluded from current grant validation. Manager/team and member/team links use composite workspace foreign keys. The later lead, assignment, conversations, media, notification, export and job modules must accept explicit workspace context, call the same authorization boundary before every query (including counts and aggregates), and recheck protected results at retrieval. Assignment activation will grant the retained timeline; ending the last applicable grant will revoke it.

## Invitations and administration

Invitations bind workspace, normalized email, role, delegated permissions and active teams. Tokens are random, stored only as SHA-256 hashes, expire after 72 hours by default and are consumed under a row lock in the same transaction that creates the unique membership and audit event. Resend creates a replacement and revokes the prior token. Acceptance requires a logged-in, verified identity with the exact normalized email.

Workspace row locking plus serializable administrative transactions prevent concurrent suspension or demotion of the last active administrator. Suspension retains identity and historical attribution. Future lead/task modules should subscribe to the `MEMBERSHIP_SUSPENDED` administrative event or call a reassignment projection at this service boundary.

Audit rows capture workspace, actor, server time, action, entity, changed fields and reason. Application APIs expose inserts and scoped reads only; a database trigger rejects update and delete. Tokens, password hashes, credentials and raw message bodies are never accepted as audit fields.
