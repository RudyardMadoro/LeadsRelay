# Phase 10 — Facebook Lead Ads Instant Forms

## Implementation checklist

- [x] Inspect the repository, requirements, Phase 1–9 progress, access rules, migrations, and shared worker.
- [x] Check the current Meta documentation for the Page subscription, lead retrieval and testing contracts.
- [x] Verify Page connection and discovery with a local HTTP provider and disposable PostgreSQL.
- [x] Verify mapping, preview, activation and immutable history.
- [x] Verify durable intake, independent retrieval and lead creation.
- [x] Verify review, replay, access controls and handover.
- [x] Verify the Angular workflows, full regression suites and production builds.
- [ ] Verify a real test submission using authorised Meta assets.

## Baseline

The working tree started clean on `main`. No repository AGENTS.md was present. V1–V10 supply PostgreSQL tenancy, IAM, contacts, leads, assignments, work, inbox, webhook deduplication and WhatsApp processing. The source/first-touch fields and existing sales access policy are reusable. The inbound review table requires a conversation and message, and the manual intake service requires a signed-in actor. Neither represents an automated form submission. No reusable typed custom fields or automatic sales assignment rules were present.

## Changes

- **Backend and integration.** A verified Page registration reserves an external Page for one workspace. The signed callback stores each owned leadgen notification under a unique provider, workspace, Page and external lead identity. Malformed or unowned items are quarantined. The Phase 7 worker retrieves the answers with the Page credential, commits them, then maps and creates business records in a separate transaction. Multiple workers can resume either phase after a restart.
- **Identity and leads.** Form leads share the manual lead service's contact and opportunity insertion rules. Lead Ads provides a submission ID, which identifies an enquiry. Contact matching uses workspace-normalised email and phone. Conflicting matches require a reviewer. Distinct submissions can produce separate opportunities for the same contact. Existing contact data and first-touch attribution survive later submissions. New leads enter the New stage and workspace queue.
- **Mappings.** Each form can have draft and active immutable revisions. A revision captures provider questions, destinations, choice translations, service and country context. Submitted answers remain arrays. Validated custom values can represent text, number, decimal, currency, date, boolean, single- and multi-select, email and phone. A changed question snapshot requires mapping review.
- **Frontend.** Integrations includes Page connections, form discovery, a tabular mapping editor with safe preview, submission history and review. Sales offers source, Page, form, campaign and submission-date filters. Lead details display retained answers, attribution, typed values and the intake timeline alongside existing follow-up work.
- **Security and recovery.** Page management requires an active workspace administrator. Submission review requires an administrator or sales manager with both sales permissions. The backend separately checks access to selected contacts and leads. Source visibility follows lead assignment. A row lock and version check serialize decisions. Shared Page configuration locking protects token replacement against an older in-flight failure. No form workflow creates an inbox thread, message or messaging preference.
- **Operations.** The submission ID is the correlation ID. Audit events retain processing, mapping and review evidence. Page health retains subscription, permissions and failure information. Counters and timers track notifications, duplicates, retrievals, failure classes, exhausted retries and processing events. The summary reports the oldest unresolved item. Encrypted raw responses expire under the configured retention window. Administrators can redact submission answer copies while retaining the deduplication key.

## Schema and upgrade verification

| Migration | Change |
| --- | --- |
| V11 | Page ownership and authorization metadata, retained Instant Forms and provider questions. |
| V12 | Generic workspace custom field definitions and values, standard contact/lead fields and per-form mapping snapshots. |
| V13 | Tenant-scoped submissions linked to durable work items, identity and attribution indexes, optional system creator and form intake activity. |

Flyway applied V1–V13 to fresh PostgreSQL 17.7 Testcontainers. The compatibility test upgrades representative pre-existing inbox, task and lead relationships. The configured local development database was at V10 with six existing leads. V11–V13 were exercised in an explicit rollback-only transaction against that database. Its persistent Flyway version remains V10.

## Acceptance evidence

The acceptance scenarios use synthetic notifications and Graph responses. Restart verification uses independently started and closed Spring Boot web servers, a loopback provider and a shared PostgreSQL database. The live callback is tracked separately.

The source for the evidence below is grouped by execution boundary. [Submission lifecycle and direct HTTP checks](../backend/src/test/java/com/leadsrelay/iam/FacebookLifecycleIntegrationTests.java) · [Crash and restart recovery](../backend/src/test/java/com/leadsrelay/iam/FacebookRestartIntegrationTests.java) · [Page and worker integration](../backend/src/test/java/com/leadsrelay/iam/FacebookPageIntegrationTests.java) · [Graph HTTP adapter](../backend/src/test/java/com/leadsrelay/iam/FacebookLeadAdsClientTests.java) · [Mapping persistence](../backend/src/test/java/com/leadsrelay/iam/FacebookMappingIntegrationTests.java) · [Typed conversions](../backend/src/test/java/com/leadsrelay/iam/FormFieldMappingTests.java) · [Angular workflows](../frontend/src/app/facebook.component.spec.ts)

| ID | Scenario | Status | Evidence | Outstanding Work |
| --- | --- | --- | --- | --- |
| AT-10-01 | Successful submission | PASSED | Signed intake, worker, mapped answers, opaque external IDs and one resulting lead in the lifecycle suite | — |
| AT-10-02 | Duplicate notification | PASSED | Five concurrent signed deliveries yield four duplicates, one submission, one lead and one capture activity | — |
| AT-10-03 | Temporary retrieval failure | PASSED | Rate-limit response, durable retry and recovery on the same item | — |
| AT-10-04 | Missing mandatory mapping | PASSED | New mandatory question invalidates the snapshot, corrected activation and replay reuse the saved answers | — |
| AT-10-05 | Custom questions | PASSED | Date, budget and multi-select values stored and retrieved with their source answers | — |
| AT-10-06 | Existing contact | PASSED | Two concurrent submissions reused the original contact ID and preserved its existing name and company | — |
| AT-10-07 | Ambiguous identity | PASSED | Two contact candidates, competing reviewer actions, one accepted decision | — |
| AT-10-08 | Campaign attribution | PASSED | Facebook intake, Instagram platform, campaign, ad set, ad and form IDs survive processing | — |
| AT-10-09 | Invalid credentials | PASSED | A credential failure updates health, reconnect and retry complete the original submission | — |
| AT-10-10 | Workspace isolation | PASSED | Direct HTTP read/replay across workspaces denied, foreign services and mappings rejected | — |
| AT-10-11 | No fabricated conversation | PASSED | Database assertions for zero conversations, messages and messaging preference events | — |
| AT-10-12 | Concurrent processing | PASSED | Concurrent worker calls produce one contact, lead and activity for one external ID | — |
| AT-10-13 | Sales handover | PASSED | Rep B reads original answers, campaign and note, outstanding task follows transfer rules, Rep A loses access | — |
| AT-10-14 | Mapping change | PASSED | Historical lead retains its revision and values, new and explicitly replayed items use updated rules | — |
| AT-10-15 | Distinct submissions | PASSED | Separate external IDs with the same contact methods remain traceable and can create distinct leads | — |
| AT-10-16 | Application restart | PASSED | Receipt survives first shutdown, injected write failure rolls back business records, third app completes with one Graph retrieval | — |
| Live Meta | Authorised real test-form delivery | BLOCKED | App ID, app secret, verification token and workspace Page credentials were unconfigured in the local environment | Provision authorised Page/form and public callback, then run the live test |

## Automated verification results

Verified on 12 December 2026.

| Check | Result | Evidence |
| --- | --- | --- |
| Backend clean build and regression suite | PASSED | Java 21, Maven wrapper `--batch-mode -o clean verify`, 75 tests across 15 suites, zero failures, errors or skips, Spring Boot executable JAR packaged. |
| Phase 10 backend tests | PASSED | 6 Graph/callback tests, 7 Page/worker tests, 9 conversion tests, 3 mapping persistence tests, 8 lifecycle tests, and 1 restart/rollback test. |
| Existing backend regression tests | PASSED | 41 tests across IAM, manual intake, pipeline and assignment, work and reminders, inbox and webhooks, WhatsApp inbound and outbound, seed, startup and migration compatibility. |
| Frontend tests | PASSED | All 17 ChromeHeadless tests passed, including 14 Phase 10 tests. HTTP fixtures exercise the Angular workflows. |
| Frontend lint and production build | PASSED | Angular ESLint and production build succeeded. Initial bundle 379.63 kB, estimated transfer 88.91 kB. |
| Repository checks | PASSED | Local documentation links resolve and `git diff --check` passes. |
| Live Meta integration | BLOCKED | Real Page, form and public callback validation require the operator assets listed below. |

An intermediate Maven run hit a Testcontainers startup timeout while the host clock advanced by nearly three hours. A fresh invocation completed the entire suite, including all seven Page tests.

## Live status and operator handoff

Production readiness is pending. The app dashboard mode, business verification, reviewed permissions, Page and lead access, working public callback, retention approval, and named asset/support owners require operational evidence. The Page credential picker uses operator-provisioned credentials. Real Graph access, advertisements and customer communications were outside the automated run. The test tool can omit advertising metadata. Use the recorded fixture results for the deterministic paid-attribution case.

Use the setup guide for the exact callback, secrets, permissions, API routes, test procedure and sign-off requirements. The mapping and troubleshooting guides cover configuration and recovery. [Setup and API](FACEBOOK_LEAD_ADS_SETUP.md) · [Form mapping](FACEBOOK_FORM_MAPPING.md) · [Troubleshooting](FACEBOOK_LEAD_ADS_TROUBLESHOOTING.md)

## File inventory

| Change | Directory | Files |
| --- | --- | --- |
| Modified | `.` | `.env.example`, `README.md` |
| Modified | `.github/workflows` | `ci.yml` |
| Modified | `backend/src/main/java/com/leadsrelay/iam` | `CredentialCipher.java`, `IntegrationService.java`, `LeadController.java`, `LeadService.java`, `WhatsAppService.java` |
| Modified | `backend/src/main/resources` | `application.yml` |
| Modified | `backend/src/test/resources` | `application.properties` |
| Modified | `frontend/src/app` | `app.component.ts`, `phase5.component.ts` |
| Modified | `frontend/src` | `styles.css` |
| Created | `backend/src/main/java/com/leadsrelay/iam` | `FacebookAnswers.java`, `FacebookLeadAdsClient.java`, `FacebookMappingController.java`, `FacebookMappingService.java`, `FacebookPageController.java`, `FacebookPageService.java`, `FacebookSubmissionController.java`, `FacebookSubmissionQueries.java`, `FacebookSubmissionService.java`, `FacebookWebhookService.java`, `FormFieldMapping.java`, `MetaWebhookAuth.java` |
| Created | `backend/src/main/resources/db/migration` | `V11__facebook_pages_and_instant_forms.sql`, `V12__form_mapping_and_custom_fields.sql`, `V13__facebook_lead_submissions.sql` |
| Created | `backend/src/test/java/com/leadsrelay/iam` | `FacebookLeadAdsClientTests.java`, `FacebookLifecycleIntegrationTests.java`, `FacebookMappingIntegrationTests.java`, `FacebookPageIntegrationTests.java`, `FacebookRestartIntegrationTests.java`, `FormFieldMappingTests.java` |
| Created | `backend/src/test/resources/meta` | `facebook-answers.json`, `facebook-leadgen.json` |
| Created | `docs` | `FACEBOOK_FORM_MAPPING.md`, `FACEBOOK_LEAD_ADS_SETUP.md`, `FACEBOOK_LEAD_ADS_TROUBLESHOOTING.md`, `PHASE_10_PROGRESS.md` |
| Created | `frontend/src/app` | `facebook-api.ts`, `facebook-integrations.component.html`, `facebook-integrations.component.ts`, `facebook-mapping.component.html`, `facebook-mapping.component.ts`, `facebook-source.component.ts`, `facebook-submissions.component.html`, `facebook-submissions.component.ts`, `facebook.component.css`, `facebook.component.spec.ts` |
