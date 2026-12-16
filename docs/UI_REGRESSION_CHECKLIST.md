# LeadsRelay UI regression checklist

This checklist records the December 2026 migration checks. Checked entries indicate the stated coverage only. Browser checks ran in Chrome with Playwright against a local production build, Spring and isolated PostgreSQL. The browser scripts and screenshot gallery are local review evidence. The repeatable repository suites are Karma/Jasmine and Maven.

## Reproduce the environment

1. Use the [Windows setup](../README.md#windows-powershell-setup) with a disposable local database and the [local seed](local-demo-seed.md). Keep `OUTBOUND_DISPATCH_ENABLED=false`. Do not enter real credentials, send real messages or connect live assets.
2. From `frontend` run `npm ci`, `npm run lint`, `npm test` and `npm run build`. Use `npm start` for interactive review. From `backend` run `.\mvnw.cmd --batch-mode verify` with Docker running. See the [results table](MANTIS_IMPLEMENTATION_PROGRESS.md#verification-record).
3. Sign in as the seeded administrator for the main screens and as a representative for restricted views. For a second workspace, bootstrap the same local identity with a unique workspace name and slug. Leave that membership without sales permissions.
4. Inspect the network panel and console during checks. One initial unauthenticated `/api/auth/me` 401 is expected when signed out. A forced expiry produces a 401 on the protected call. Inspect other failures. Avoid including cookie contents or credentials in screenshots.

## Browser workflows

- [x] Start at `/` signed out. Check that the login form appears. Open `/leads` directly, sign in, choose a workspace and confirm that the requested view opens. Refresh to confirm cookie restoration. Sign out and confirm the login route.
- [x] Switch from sales to the second workspace. Confirm the users page opens, sales links disappear and the earlier lead is absent. Use browser Back and check access denied. Switch back and confirm the sales dashboard is repopulated.
- [x] As a representative, open `/users` directly and check access denied. In a signed-in session invalidate the local test session, then navigate to tasks. Expect sign-in with a session expiry message.
- [x] Set a reversed custom date range on the dashboard, check validation, restore the 30-day period and open upcoming follow-ups. Check the URL contains the expected work filter.
- [x] Add a lead with a unique contact and active service. Search by title, open the result, go back and forward and check the search survives navigation. Select Facebook Lead Ads and check the filter URL.
- [x] Move a lead to Contacted, mark Lost with a reason and reopen it. Filter the pipeline, drag a contacted card to Qualified, confirm with a qualification summary, use the card action to mark Won and reopen. Verify the card returns to the prior open column.
- [x] Claim a seeded unassigned lead as an eligible representative. As a manager, assign an owner, post a note, create and complete a task, then transfer ownership with a reason. Reload the lead and verify the note and completed task remain.
- [x] Edit an internal note and change an open task's title and assignee. Cancel with confirmation. Open an unread reminder as a representative and verify the linked lead task section.
- [x] On a narrow screen open a conversation, inspect message history, refresh and verify eligibility is requested again. Open lead context, return to messages and back to the list. Check that the browser issued no reply request.
- [x] Create a team, assign a user, rename and archive it. Invite an existing local identity, accept the invitation on the workspace chooser, change the member's role, suspend and reactivate. Create and deactivate a service.
- [x] Open the WhatsApp number dialog with Enter at 360 px. Verify focus starts inside the dialog, Tab remains inside, the dialog fits and Escape restores focus to the opener. Close without submitting any credentials.
- [x] Toggle the mobile drawer, dismiss with Escape and switch to dark mode. Reload immediately. At desktop width collapse navigation and reload. Confirm both preferences persist.

## Automated contract checks

- [x] **Session and access.** Cancel in-flight scoped reads, reject delayed writes for the prior workspace, exclude suspended memberships, respect a cancelled leave guard and cancel sibling requests on expiry. Check guard and navigation policy agreement.
- [x] **Sales.** Test inclusive date ranges, queue totals independent of page size, visible owner counts, follow-up types, contact reuse, unchanged-retry idempotency, retained answers, stage validation and stale versions. There is no general lead-update endpoint.
- [x] **Assignments and work.** Check claim conflicts, collaborator search, versioned task transfer, timezone conversion, reminder refresh and loss of access. Exercise create, edit, reassignment and completion requests.
- [x] **Inbox.** Test rapid thread changes, history ordering, attachments, referrals, unread state, uncertain responses, explicit consent and opt-out. Use HTTP fixtures for closed-window templates and parameter keys. After queuing or discarding a zero-parameter template, require another selection before sending.
- [x] **Administration and integrations.** Check that native form navigation is prevented, grants govern service reads, the manual WhatsApp secret is cleared and connection failures do not echo it. Exercise candidate validation, replay limits, Facebook Page discovery, unsaved mappings, activation, reconciliation, retry and dismissal with fixtures.
- [x] **Server regressions.** Run the Maven wrapper tests including IAM, migration compatibility, leads, work, inbox integrations, WhatsApp and Facebook. Provider tests use local fixtures.

## Responsive matrix

At each size, open dashboard, leads, add lead, lead detail, pipeline, contacts, queue, assignments, tasks, follow-ups, reminders, inbox, thread, users, teams, services, invitations, audit, WhatsApp, Facebook, webhooks, review queue, profile and workspace selection. Check for one app root, the intended URL, no page-level horizontal overflow, no clipped hidden-overflow button labels and no unexpected console or request errors. Inspect wide tables and Kanban columns inside their own scroll containers. Sign-in width was checked separately.

| Viewport | Signed-in destinations | Sign-in width |
| --- | --- | --- |
| 1920 × 1080 | 24 passed | Passed |
| 1440 × 900 | 24 passed | Passed |
| 1366 × 768 | 24 passed | Passed |
| 1024 × 768 | 24 passed | Passed |
| 768 × 1024 | 24 passed | Passed |
| 390 × 844 | 24 passed | Passed |
| 360 × 800 | 24 passed | Passed |

## Further release checks

- [ ] On physical phones, confirm touch targets, scrolling with the software keyboard open and device rotation. Repeat the main flow in Safari and Firefox.
- [ ] Test with a screen reader, 200% zoom, reduced motion and a contrast audit in both themes. Spot checks and width assertions do not establish WCAG conformance.
- [ ] On the target host refresh a deep link and verify that real API errors and missing static files are never rewritten as the app shell.
- [ ] Check high-volume workspaces, slow connections and simultaneous assignment changes by two people. Automated tests cover simulated conflicts. Provider certification is outside this local regression run.
