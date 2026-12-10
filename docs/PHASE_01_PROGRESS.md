# Phase 1 progress

Last updated: 10 December 2026 (Africa/Johannesburg).

## Engineering milestone

| Area | Status | Evidence / blocker | Owner |
|---|---|---|---|
| Repository and stack | Verified locally | Spring Boot/Angular shells, pinned manifests, wrapper, lockfile; clean backend/frontend builds passed | Engineering owner (unnamed) |
| Reproducible local setup | Implemented | Root README, safe `.env.example`, Compose PostgreSQL | Engineering owner (unnamed) |
| Migration foundation | Verified locally | Flyway `V1` applied to fresh PostgreSQL 17.7; restart found version 1 with no migration necessary; ORM DDL disabled | Engineering owner (unnamed) |
| CI definition | Implemented, hosted run not observed | GitHub Actions targets PR/push to actual integration branch `main` | Repository owner |
| Secrets | Confirmed in repository design | Meta credentials are unnecessary; real `.env*` ignored | Engineering/security owner (unnamed) |

The Phase 1 engineering foundation is complete locally. A workflow file is not evidence that hosted GitHub Actions passed; hosted CI remains unverified until a push or pull request runs it.

## Pilot decisions

All pilot identities and approvals remain **Pending verification**: provider name, sponsor/product owner, workspace admin, sales manager, reporting viewer, Pilot Rep A, Pilot Rep B, business portfolio admin, app admin, each asset owner, test operator and production approval owner. Proposed scope is a WhatsApp-first continuity/handover exercise with two reps. See the decision log in [phase-01-meta-readiness.md](phase-01-meta-readiness.md).

## Channel readiness

| Channel | Test | Production | Primary blocker | Owner / next action |
|---|---|---|---|---|
| WhatsApp Cloud API | Pending verification | Blocked | No evidenced app, portfolio, WABA, phone, recipients or owners | Business + app admins: inventory assets |
| Facebook Lead Ads | Pending verification | Blocked | No Page/form/lead access; no review evidence | Page owner + app admin: identify test form and grants |
| Facebook Page Messenger | Pending verification | Blocked | No Page/testers/subscriptions; no review evidence | Page owner + app admin: establish test roles |
| Instagram messaging | Pending verification | Blocked | No professional account/path/test users; no access evidence | Asset owner + app admin: choose Instagram Login vs Facebook Login |

## Verification evidence

- Repository remote: `https://github.com/RudyardMadoro/LeadsRelay.git` (matched expected value on 10 December 2026).
- Public Meta documentation: linked per finding in the readiness document; checked 10 December 2026.
- Dashboard/asset evidence: none supplied or accessed.
- Hosted CI evidence: none; no push was made.
- Local checks (10 December 2026): `backend\\mvnw.cmd --batch-mode clean verify` passed (1 integration test); frontend lint passed, Karma/ChromeHeadless passed (1 test), production build passed, and `npm audit --omit=dev` found 0 vulnerabilities. Docker Compose PostgreSQL 17.7 became healthy on host port 55432. Fresh application startup returned health `UP` and applied `V1`; restart returned health `UP`, recognised schema version 1, and reported no migration necessary.

## Phase boundary

Deferred: domain tables for leads/conversations/assignments/connectors, user/role management, capture, routing, shared inbox, webhook endpoints, live messaging, Meta asset mutations, access grants and review submissions. Engineering completion and production Meta access are separate milestones.
