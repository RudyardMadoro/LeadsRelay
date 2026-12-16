# LeadsRelay frontend migration report

Review date 16 December 2026. The work started on main at `966b1ae`. Changes remain in the working tree for review. Spring application code, migrations, Docker Compose and the development proxy are unchanged.

## Implementation

- [x] **1. Establish the baseline.** Reviewed the existing tabs, three bootstraps, numbered components, access rules, integration contracts and tests. Captured the original UI before migration. See the [implementation plan](MANTIS_IMPLEMENTATION_PLAN.md).
- [x] **2. Integrate Mantis.** Adapted [Mantis Free Angular v5.3.0](https://github.com/codedthemes/mantis-free-angular-admin-template/tree/v5.3.0) at `23ed15fed953ea9176facf1b8e366b7bb4d465af`. The original manifest targets Angular 21.0.3. Kept the existing Angular 21.2.27 framework, CLI 21.2.32, TypeScript 5.9.3 and RxJS 7.8.2. Added `@angular/router` 21.2.27, `bootstrap` 5.3.8 and Bootstrap's required peer `@popperjs/core` 2.11.8. Removed no direct npm packages. See [design system and licensing](UI_DESIGN_SYSTEM.md).
- [x] **3. Replace the shell.** One standalone root, lazy routes, expandable navigation, breadcrumbs, search, quick intake, notifications, profile, theme switch, compact rail and mobile drawer. Only display preferences persist in local storage. See the [route and access matrix](FRONTEND_ARCHITECTURE.md).
- [x] **4. Migrate identity.** Sign-in, invitation acceptance, workspace selection and switching, read-only profile, access denied, expiry and sign-out. Workspace changes destroy scoped components, cancel pending requests and reload effective access.
- [x] **5. Migrate sales discovery.** Real, permission-scoped dashboard, contact lookup, filterable lead table, URL state, source filters, duplicate and related-lead review, manual intake and idempotent retries.
- [x] **6. Migrate lead detail and pipeline.** Retained attribution, answers and activity, linked conversations, ownership and work. The server supplies the board columns. Dragging and the stage button open the same validated dialog. Changes appear after the server accepts the version.
- [x] **7. Migrate handover and daily work.** Assignment queue, claim, collaborators, transfer with reason and selected task versions, task lifecycle, personal follow-ups, notes, reminders and read receipts.
- [x] **8. Migrate communications.** Three-panel inbox, mobile panel navigation, loaded-list search, channel and assignment filters, message history, media links, referrals, lead context, eligibility, consent evidence, templates and delivery status. Uncertain replies are blocked from automatic retry. A new template send requires a deliberate selection.
- [x] **9. Migrate administration and integrations.** Members, roles and grants, teams, invitations, audit history, service configuration, WhatsApp health and connection forms, webhook failures, matching review, Facebook Pages, forms, mapping revisions and submission review. The existing mapping leave guard remains active.
- [x] **10. Verify and document.** Rechecked the production build in Chrome against a temporary PostgreSQL instance and local Spring server. Captured the original and migrated interfaces outside the repository. See [regression steps](UI_REGRESSION_CHECKLIST.md).

## Verification record

Used Node 22.22.0, npm 10.9.4, ChromeHeadless, Java 21, the project Maven wrapper and disposable PostgreSQL. The browser run used the local demo seed, outbound dispatch disabled and an isolated provider configuration. No live Meta resources or real WhatsApp messages were used.

| Check | Observed outcome |
| --- | --- |
| Original frontend | Lint and production build passed, 379.63 kB initial, 17 tests passed |
| Incremental checks | Initial styling passed 17 tests. Routing and sales checks exposed route reuse and subscription issues. After corrections 44 tests passed. Session coverage brought the suite to 50 |
| `npm ci` | Passed with strict peer resolution. Windows initially locked esbuild during an earlier install |
| `npm ls --all` | Passed with the complete dependency tree resolved, including Bootstrap's Popper peer |
| `npm run lint` | Passed under the existing Angular ESLint configuration |
| `npm test` | 60 of 60 passed in ChromeHeadless, including permission changes, routed forms, dashboard scope and duplicate-send prevention |
| `npm run build` | Passed. Initial 490.55 kB, estimated transfer 107.41 kB. The original 500 kB warning budget remains in place |
| `.\mvnw.cmd --batch-mode verify` | Passed. 75 tests across 15 suites, zero failures, errors or skips |
| Playwright and Chrome | 24 signed-in destinations at seven sizes, 168 checks. Sign-in also passed at all seven widths. No unexpected redirects, repeated identical GETs per initial page, page overflow, clipped hidden-overflow buttons, duplicate roots or console errors in that matrix |
| Dependency audit | `npm audit --omit=dev` reported zero vulnerabilities. The full `npm audit` exited with findings for 37 packages, including 33 moderate, three high and one critical |

The signed-out session probe and a forced session expiration returned the expected HTTP 401 responses in separate authentication checks. Browser testing found and resolved an empty root route, preference persistence on immediate refresh, administrative forms triggering native navigation, and dialog focus restoration. The checklist distinguishes HTTP fixture tests from live browser checks.

The machine's npm configuration had legacy peer handling enabled. The first top-level dependency check passed, but the full tree revealed an unmet Bootstrap peer. Popper is now pinned explicitly. The strict rebuild produced identical hashes for all 48 top-level browser output files compared with the build used in the final browser checks. For strict verification, use the following process-level settings in PowerShell before installing. The user's npm configuration is unchanged.

```powershell
$env:npm_config_legacy_peer_deps = 'false'
$env:npm_config_strict_peer_deps = 'true'
npm ci
npm ls --all
```

## Remaining work and release considerations

- [ ] Review the development dependency audit separately. The critical finding concerns `websocket-driver`. The high findings concern `http-proxy-middleware`, `sockjs` and `tar`. Evaluate compatible build-tool updates and retest before applying them. No automatic audit fix was applied.
- [ ] Review Spring's disabled CSRF filter before production. The migration keeps the same session, normal Angular XSRF behavior and backend authorization. The current WhatsApp setup still requires operator-entered credentials. Use server-managed onboarding if browser entry must go away.
- [ ] Add API support before offering general lead editing, configurable stages, full reporting, team-wide task views, editable account or workspace settings and additional messaging channels. No placeholder pages are linked.
- [ ] Add server filtering and aggregate endpoints for larger workspaces. Advanced lead filtering can require the entire visible set. Inbox search covers loaded conversations, with no server-provided latest preview or overall unread count. The [architecture notes](FRONTEND_ARCHITECTURE.md#api-boundaries) explain additional constraints.
- [ ] Verify production route fallback and physical-device accessibility. Chrome emulation covered the requested sizes. A full screen-reader audit, other browser engines and live-provider certification remain separate.

## Running locally

Follow the [PowerShell setup](../README.md#windows-powershell-setup) to start PostgreSQL and load the local environment. In `backend`, run `.\mvnw.cmd spring-boot:run`. In another terminal run `npm ci` and `npm start` in `frontend`. Open [LeadsRelay](http://localhost:4200). A fresh database needs [initial bootstrap](../README.md#first-local-login-phase-2-bootstrap) or the [local demo seed](local-demo-seed.md). Keep outbound dispatch disabled for the seed.

Suggested commit message for manual review

```text
feat(frontend): migrate LeadsRelay to Mantis and guarded Angular routes
```
