# LeadsRelay frontend architecture

Phase 17 extends the existing billing route, workspace service, subscription banner and platform billing tabs. The callback matches a local payment reference and requests authenticated verification. Only a server decision can change the displayed result. No card fields or gateway secrets enter Angular. See [gateway architecture](PHASE_17_PAYMENT_GATEWAYS.md).

## Startup and routing

The existing Angular CLI application starts once in `frontend/src/main.ts`. The standalone root renders one router outlet. `app.config.ts` registers HTTP with Angular's default XSRF support, a session interceptor, display preferences, initial session restoration and router scroll restoration. Keep the existing development proxy and same-origin /api URLs. Production hosts serve [public route metadata shells and the app.html fallback](PHASE_18_SEO_DEPLOYMENT.md) and pass /api through to Spring without an SPA fallback.

`app.routes.ts` lazy loads business screens. `core/permissions/navigation.ts` supplies menu names, icons and privilege checks to both routing and navigation. A missing policy fails route construction. The root opens the [public website](PHASE_18_MARKETING_WEBSITE.md) for anonymous visitors. Signed-in users follow the existing platform, onboarding and workspace landing rules. The lazy marketing group follows existing routes and owns the public wildcard. Signed-in integration settings take priority over overlapping public paths. Reporting-only members have aggregate dashboards. Record-level links remain subject to current sales access.

| Route | Scope and purpose |
| --- | --- |
| /, /product, /pricing, /contact, /book-demo | Public layout, catalogue and forms. See the [route inventory](PHASE_18_MARKETING_WEBSITE.md). |
| /platform/acquisition | MFA-protected customer acquisition and configuration |
| /login, /workspaces, /denied | Sign in, accept invitations or change workspace, recover from denied navigation |
| /profile | Read-only identity, active role, workspace and effective permissions |
| /settings | VIEW_SETTINGS. Workspace, teams, services, custom fields, pipelines, routing, availability, reminders, channels and history with section-specific grants |
| /dashboard | VIEW_SALES_DATA. Lead totals, acquisition, sources, pipeline, owner results and recent activity. /sales-snapshot redirects here. |
| /analytics, /reports | Shared reporting component, workspace filter state, KPI comparisons, accessible charts, details and streamed CSV |
| /commissions | Commission visibility and action grants. Session preferences hide disabled registers. |
| /report-settings | MANAGE_REPORTS or COMMISSION_CONFIGURE, with separate controls |
| /contacts | Sales visibility, contact search and related leads |
| /leads, /leads/new, /leads/:id, /pipeline | Sales visibility, paged list, duplicate-aware intake, continuity and workflow actions |
| /unassigned, /assignments | Sales visibility, queue and assigned work. Eligibility and management require server checks |
| /tasks, /follow-ups, /reminders | Sales visibility, personal work, due filters and durable reminders |
| /inbox, /inbox/:id | Sales visibility. A child thread leaves the parent list mounted |
| /integrations/instagram | Workspace administrators authorise, verify and disconnect Page-linked Instagram accounts and inspect channel health |
| /integrations/messenger | Workspace administrators authorise, select, validate and disconnect Facebook Pages |
| /integrations/whatsapp | Administrators can connect. MANAGE_SALES permits monitoring |
| /integrations/webhooks, /integrations/reviews | MANAGE_SALES, failed events, replay and matching |
| /integrations/facebook | Administrator configuration. Administrators and sales managers with both MANAGE_SALES and VIEW_SALES_DATA can review submissions |
| /users, /teams, /invitations, /audit | MANAGE_USERS, MANAGE_TEAMS, MANAGE_INVITATIONS and VIEW_AUDIT respectively. Team user selection also requires member access |
| /services | VIEW_SALES_DATA to list. MANAGE_SALES to create. Deactivation uses the selected list entry and requires both grants |

## Subscription access

The active membership carries a billing summary. Permission checks precede commercial route guards. The admin layout provides SubscriptionStore, which refreshes the summary during visible sessions. Billing administrators use /billing during onboarding, active service and billing recovery. Platform operators use /platform/billing. A 402 response can show a scoped explanation and a plan comparison link. A 403 remains a role error. See [Phase 16](PHASE_16_SUBSCRIPTIONS_BILLING_ENTITLEMENTS.md).

## Data and session lifecycle

- Spring issues an opaque HttpOnly cookie. The client loads /api/auth/me on startup, after login, invitation acceptance and successful workspace changes. The initial optional probe tolerates an absent session. Other unauthenticated probes can return 401. A 401 during scoped work clears identity, cancels pending workspace calls and redirects to sign-in. Role and assignment checks remain authoritative in Spring.
- Switching first navigates out of the scoped layout, respecting the leave guards for workspace settings and Facebook form mapping. Components and the layout-scoped reminders service are destroyed. The interceptor cancels in-flight workspace calls and rejects old URLs on delayed subscriptions. Only after the server selects a workspace and confirms the membership does routing enter a fresh layout. No customer records, tokens or permissions are kept in browser storage. Search terms and filter values in URLs can appear in browser history.
- Feature services call `WorkspaceApi` with typed results and versioned requests. Facebook views retain keyed subscriptions, their existing cancellation rules and confirmation prompts. Reactive forms, signals, RxJS cancellation and per-component resources keep state local. The sidebar and header share a single reminders request with the list. Opening the list after two seconds rechecks reminders unless a request is already in progress.
- Manual intake retains the idempotency key on an unchanged retry. Workflow actions wait for a successful versioned response. The handover form submits each selected task version alongside the lead version. Failed or uncertain sends are never automatically repeated. The WhatsApp connection form accepts the existing manual credential in a password control, clears it on submission and never displays a saved credential. The development invitation token is available only for the current invitation.
- For regression coverage and known constraints see [the verification checklist](UI_REGRESSION_CHECKLIST.md) and [progress](MANTIS_IMPLEMENTATION_PROGRESS.md).

## API boundaries

- The [settings API](WORKSPACE_CONFIGURATION.md#settings-api) uses versioned writes. `/settings/lead-schema` supplies the service, pipeline, stage and field definitions for intake, boards and edits. The server enforces stage transitions and required answers. The [routing API](AUTOMATIC_ROUTING.md#api-and-access) supplies rule choices, version history, preview and explicit rerouting.
- See [report API and metric definitions](REPORTING_METRICS.md) and [commission API](COMMISSION_MANAGEMENT.md). The dashboard reads aggregate endpoints. Filter changes are router navigation, requests are cancelled on scope changes, and exports link directly to an authenticated server download. The older sales snapshot remains available for inbox quick actions.
- /pipeline provides visible stages and records and accepts pipeline, stage and field filters. KPI totals use the visible projection and stable reporting categories. Unassigned uses its separate scoped queue total. Acquisition and source filters use the workspace calendar and are independent of all-time KPIs. Current-owner counts are descriptive, with no historical conversion attribution.
- /leads handles ordinary paging, filters and search. Arbitrary sorting, name-based representative matching and created-date ranges require a complete visible projection. The client uses the pipeline, or walks filtered pages when necessary. Large workspaces would benefit from server sorting, date/owner filters and aggregate reports. List projections do not supply next task times. The custom answer editor uses `/leads/{id}/fields`.
- Contacts require a search and return up to 20 matches. The task report supplies a separate scoped team view with lead references. The first task uses workspace-local input. The active membership from /auth/me supplies the timezone for workspace date formatting.
- Lead details and the inbox share `NotesComponent` and the workspace-scoped `/leads/{lead}/notes` endpoints. The inbox shows the latest three notes and expands the returned history in batches of ten. The server returns `canChange` for each note and checks authorship or sales management rights again on edit or redaction. Reporting viewers cannot write notes.
- The inbox keeps non-empty note drafts in memory by workspace, conversation and lead. Session invalidation clears them. Switching threads cancels the old history read while the draft owns any pending create request. Retrying an unchanged draft reuses its `Idempotency-Key`. Note text never enters the reply form or message API.
- The [Messenger integration](PHASE_11_FACEBOOK_MESSENGER.md) shares the existing inbox. The settings screen starts a server-side Facebook Login flow. The browser gets a return status and a list of authorised Pages. The backend holds the grant and Page tokens. The thread reuses lead context, reply eligibility, read cursors and the delivery state display. The document and media links use permission-checked application URLs.
- The server filters conversations by channel, Page connection and search text before pagination and returns a latest message preview. An unread counter refreshes while the layout is visible, subject to the same workspace and assignment checks. A lead inspects one visible inbox page with an explicit option to check older pages. Historical ownership names may be unavailable after assignment ends. Timeline evidence remains on the server.
- Public registration follows the platform registration policy. The API has no profile update, invitation listing, calendar or standalone template library. The menu omits unavailable destinations. Role updates submit the chosen role and additional grants. The member list gives effective grants only, so redundant explicit grants that duplicate role defaults cannot be distinguished.
- Spring SecurityConfig disables server-side CSRF validation in this checkout. The migration preserves existing cookie, HTTP and proxy behavior. Review that backend configuration separately before production.
