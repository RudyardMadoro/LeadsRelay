# LeadsRelay frontend migration plan

## Baseline and constraints

Reviewed main at 966b1ae with a clean working tree. No repository AGENTS.md was present. The requirements, README, IAM and provider runbooks, progress records through Phase 10 and Spring controllers/services define the boundary. Later roadmap entries in the requirements do not imply a usable API.

The Angular CLI application uses strict standalone Angular 21.2.27, CLI/build 21.2.32, TypeScript 5.9.3, RxJS 7.8.2, npm, Karma/Jasmine and ChromeHeadless. Use the existing Node 22.22.0 installation. The development proxy forwards /api to localhost:8080. Baseline lint and production build succeeded (379.63 kB initial). Chrome launch required execution outside the sandbox. Results are tracked in the progress log.

Three bootstraps in main.ts mount the root and two additional DOM hosts. The root also conditionally instantiates assignment and work panels. One inline template owns tabs, session, IAM, sales, filters, intake, detail and service state. The three numbered components combine HTTP, forms, permission checks and presentation, often with untyped responses. The Facebook components already have request cancellation, detailed reconciliation tests and an unsaved mapping check. Global green styles target bare elements. There is no router, deep linking, display preference service or comprehensive permission-based navigation. Some mutations can finish against a changed workspace. Tests exercise branding, stages, timeline and the Facebook flows.

## Foundation

Use [Mantis Free Angular v5.3.0](https://github.com/codedthemes/mantis-free-angular-admin-template/tree/v5.3.0) at 23ed15fed953ea9176facf1b8e366b7bb4d465af, MIT © 2025 CodedThemes. Its Angular 21.0.3 manifest uses the same TypeScript and RxJS. Match router to the local framework at 21.2.27 and use Bootstrap 5.3.8. Adapt the template's SCSS settings, admin and authentication wrappers, navigation, cards, tables, local Inter and Tabler outlines. Keep font and template licences. Skip template application scripts, sample data, ads, demo auth and optional chart, menu and animation dependencies. Check peer resolution, bundle budgets, keyboard access, narrow layouts and dark-mode contrast.

## Sequence and regression gates

For the final dependency list, including Bootstrap's required Popper peer, and actual results see the [implementation report](MANTIS_IMPLEMENTATION_PROGRESS.md).

1. [x] Map workflows, effective privileges, API contracts and baseline checks. Save the baseline build for visual comparisons.
2. [x] Add only needed npm dependencies, local licensed assets, palette, typography, Bootstrap and shared UI.
3. [x] Use a single standalone root and lazy Angular routes. Share route and navigation policies. Add the responsive Mantis shell, active links, breadcrumbs, search, display settings and mobile focus handling.
4. [x] Restore cookie sessions through /auth/me. Preserve login, logout, invitations and explicit workspace selection. Unmount scoped views and cancel requests before changing tenants. Re-read permissions and redirect safely. Retain default Angular XSRF support and existing Spring behavior.
5. [x] Deliver scoped dashboard, contact lookup, paginated lead search, Facebook filters, duplicate and related-opportunity review, idempotent manual intake.
6. [x] Deliver lead detail with retained Facebook answers, attribution, paginated history, workflow validation, versioned movement, Won, Lost and reopen. Use the server pipeline and visible records for charts.
7. [x] Migrate claim, assignees, collaborators, transfer with selected task versions, notes, task lifecycle and reminders. Share lead work with the detail page.
8. [x] Migrate inbox, history, attachments, referral, unread state, reply eligibility, approved templates, preference evidence, idempotency and uncertain outcomes. Never retry sends automatically.
9. [x] Migrate members, roles, teams, invitations, audit, services, channel health, manual connection, review, Facebook forms, mapping and submissions. Preserve unsaved-change guards.
10. [x] Run incremental lint, tests and builds, final npm ci and Maven wrapper verification, then browser checks with isolated PostgreSQL and dispatch disabled. Exercise all requested viewport sizes and both themes. Record limitations separately.

## Permission and data risks

Effective membership grants and role gates differ. A workspace admin does not necessarily have sales access. The server applies assignment and team predicates independently to lead, queue, conversation and contact reads. Do not infer workspace totals from pages, expose raw internal identifiers as form inputs, store customer data in display preferences or automatically replay writes. Preserve the backend's same-origin cookie contract. Spring SecurityConfig currently disables its CSRF filter. Frontend work cannot add server verification. Do not change Spring or migrations.

No general lead edit endpoint, complete reporting service, configurable-stage editor, global inbox text search, team task list, user profile update or Messenger/Instagram setup was identified. Only expose supported actions. Check denial, stale versions, old requests after switching, deep links, refresh, browser history, validation errors and empty responses. Use fixture or isolated local data throughout. Never contact live Meta assets.
