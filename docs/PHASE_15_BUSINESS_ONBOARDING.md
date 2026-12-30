# Business registration and platform administration

See the [delivery log and acceptance evidence](PHASE_15_PROGRESS.md), [registration walkthrough](BUSINESS_REGISTRATION_GUIDE.md), [mail configuration](EMAIL_CONFIGURATION.md), [operator runbook](PLATFORM_ADMIN_GUIDE.md) and [commercial design](FUTURE_SUBSCRIPTIONS_AND_BILLING.md).

## Architecture and migration

The existing workspace is the registered business. The client submits a retry key for a draft. The server assigns independent registration and workspace identifiers. CRM, reporting, assignments and channel records keep their workspace keys. A global app_user can hold many memberships. The owner is a user referenced through the composite membership key. A future business group could relate branches without weakening that constraint. Platform administration is independent of workspace roles.

Before upgrading, back up PostgreSQL, check Flyway validation, configure mail and verify the external origin. Roll out schema and backend together with workers stopped, then update the SPA and restart workers. Check the Flyway history and compare per-workspace lead, conversation, assignment and integration totals to the backup. Test on a restored copy before production. Restore the backup and prior binaries together if necessary. No data is dropped by these migrations.

* V24 adds registration drafts, policy, account and session state, platform administrators, immutable platform events, notification jobs and a sanitized channel health view. Existing businesses keep ACTIVE access and bypass the wizard. No historical launch, verification or agreement times are inferred. A sole active administrator with no other administrator is used as owner. The directory flags all other legacy cases for review. Resolve these using independent business evidence. No ownership transfer UI is included.
* V25 projects retained drafts and workspaces into a directory. Completed drafts join to one business. Newly registered businesses keep a UUID-based slug. Duplicate display names are permitted.
* V26 preserves service roster checks and excludes suspended global identities from assignment. Pending invitation insertion is serialized without rewriting historical invitations.

## Session and lifecycle

The session cookie remains HttpOnly and SameSite Lax. Production requires HTTPS, SESSION_COOKIE_SECURE=true and an exact ALLOWED_ORIGIN without a trailing slash. Spring CORS permits that origin. Browser mutations reject mismatched origins and cross-site fetch metadata. Preserve Origin through proxies. Signed webhooks have separate verification. Existing opaque sessions recheck the account, active membership, lifecycle and grants. There are no separate refresh tokens, WebSocket sessions or external task brokers in this application.

Drafts record steps 2 and 3 outside workspace. Verification requires the emailed secret and original password. A password alone cannot claim an address. The transaction creates the account, workspace, Sales team, owner membership with explicit sales grants and the existing V20 Sales pipeline. Repeated verification is refused. Failed provisioning rolls back and permits another attempt with the same unexpired link. A signed-in verified user may confirm the current password to register another business. An existing account cannot be linked by supplying an address on the anonymous endpoint.

The owner saves configuration at step 4, completes or skips invitations and connections at steps 5 and 6, then launches at step 7. Progress is monotonic. Returning to edit does not revoke earlier completion. Step 8 means setup finished. Regional validation uses Java currency and timezone catalogs. Dates in reports already use the workspace timezone. The shared Angular date pipe applies regional preferences. Team-based round robin uses the Phase 13 engine and an empty pool leaves leads unassigned. Invitations can be accepted before launch. Only the verified owner can perform setup until launch.

| From | Operation | To |
| --- | --- | --- |
| Verified draft | Provision | ONBOARDING |
| ONBOARDING | Launch with automatic activation | ACTIVE |
| ONBOARDING | Launch with manual review | PENDING_APPROVAL |
| PENDING_APPROVAL | Approve | ACTIVE |
| ACTIVE | Suspend or deactivate | SUSPENDED or DEACTIVATED |
| SUSPENDED or DEACTIVATED | Reactivate | ACTIVE |

Launch locks the workspace, checks ownership and verification, legal versions, business data, regional validity, active services, typed NEW/WON/LOST outcomes and step progress. The pipeline editor validates graph reachability. Launch retries return the current result without another notification. Suspended and deactivated workspaces cannot relaunch. No rejection, archive or permanent business deletion is implemented.

Suspension keeps membership and data. Invitations are revoked and queued or retryable outbound sends are blocked for manual review. Dispatch checks the last lifecycle change so stale sends cannot simply resume. Already transmitted provider requests cannot be recalled. Signed, deduplicated webhook intake continues. The item and media workers defer processing until active. Normal retries then apply, including review if provider content is no longer available. Reminders and routing retries exclude inactive workspaces. Privacy retention and expired grant cleanup remain independent. Administrative notifications still go to the owner.

## HTTP reference

All paths are relative to /api. JSON bodies use the records in RegistrationController, OnboardingController and PlatformController. Errors use error.code and error.message. Do not send credentials in query strings.

| Method and path | Purpose |
| --- | --- |
| GET registration | Availability, verificationCodes flag and policy document links and versions |
| POST registration | Save profile and a fresh UUID requestId. Reuse that ID on retry |
| POST registration/admin | Supply the requestId, administrator details, password and confirmation, document versions and affirmative checks. Existing users also send existing=true with their session |
| POST registration/verify | Exchange token and password once for a session |
| POST registration/verify-code | When enabled, exchange email, eight-digit code (string) and original password for the same single-use verification session |
| POST registration/resend, registration/correct | Generic resend by email or correct a pending draft with requestId, original password and replacement email |
| POST registration/join | Create an invited user using the invitation secret, name and new password |
| POST invitations/accept | Existing signed-in invited user accepts the emailed token |
| POST auth/login, auth/workspace, auth/logout and GET auth/me | Existing session operations with pending verification, lifecycle, owner, step and platform indicators |
| GET workspaces/{wid}/onboarding | Saved configuration, invitations, assigned numbers, channels and launch checks |
| PUT workspaces/{wid}/onboarding | Save profile, regional fields, services and typed pipeline with versions and assignment selection |
| POST workspaces/{wid}/onboarding/invitations, progress, whatsapp/{asset}, launch | Issue batch, advance optional step, verify assigned number or launch |
| POST workspaces/{wid}/invitations/{id}/resend and DELETE workspaces/{wid}/invitations/{id} | Replace or revoke |
| POST platform/authenticate | Confirm password and TOTP for the current session |
| GET platform/{section} | overview, businesses, registrations, users, channels, audit or settings |
| GET platform/businesses/{id}, platform/users/{id} | Business metadata with aggregate usage or account memberships |
| POST platform/businesses/{id}, platform/users/{id} | Send action, reason and version. A stale or invalid transition returns 409 |
| POST platform/registrations/{id}/resend | Rate-limited draft verification request |
| PUT platform/settings | Save enabled, manual, verify_minutes, invite_hours, rate, support and version |

The platform role never grants a workspace session. Direct business operations return 423 on an inactive business, 404 for an unrelated workspace and 403 for insufficient grants. The selector retains active memberships so the user can leave an unavailable tenant. Account suspension revokes all sessions. The role grant and authenticator never appear in the business invitation schema.

## Dependencies and limits

Existing Messenger and Instagram Facebook Login flows retain their own server-side state, permissions, signed callback and asset selection. Lead Ads uses operator-provisioned Page credentials. The onboarding number selector uses WHATSAPP_ONBOARDING_ASSETS, a private JSON object keyed by workspace UUID then asset alias. Each entry contains name, wabaId, phoneNumberId, token, environment and productionApproved. Only the alias and label reach the selector. Use URL-safe aliases. The server calls the existing verification and subscription implementation. If no asset is assigned, ask the operator to complete setup or skip. No shared authorization is inferred across channels. Keep the existing credential encryption key stable. Follow [WhatsApp](phase-08-whatsapp-cloud-api.md), [Lead Ads](FACEBOOK_LEAD_ADS_SETUP.md), [Messenger](FACEBOOK_MESSENGER_SETUP.md) and [Instagram](INSTAGRAM_SETUP_GUIDE.md) for provider setup.

No public password reset or business logo storage existed. Neither was added. The invitation table supports teams. Individual service coverage uses workspace settings after acceptance. Draft changes before administrator submission can be restarted. Verified owners resume at the last saved step. A policy URL must point to an actual approved version. The server checks configuration and submitted versions. Operators must verify legal sufficiency and remote availability. Provider app approval, callback registration, permissions, SMTP deliverability and live account behavior need separate validation.

### Provider validation references

For the production pilot review [Facebook Login for Business](https://developers.facebook.com/documentation/facebook-login/facebook-login-for-business) for the selected assets, requested permissions and app review. Use the [Messenger setup guide](https://developers.facebook.com/documentation/business-messaging/messenger-platform/get-started) and [Instagram API with Facebook Login](https://developers.facebook.com/documentation/instagram-platform/instagram-api-with-facebook-login/) to verify each channel separately. The existing Lead Ads Page grant must permit [lead retrieval](https://developers.facebook.com/docs/marketing-api/guides/lead-ads/retrieving/).

The WhatsApp selector reuses the deployed Cloud API connection method. It does not add Embedded Signup. Review [Meta’s Embedded Signup overview](https://developers.facebook.com/documentation/business-messaging/whatsapp/embedded-signup/overview) and validate the account model against pilot assets before designing a fully self-authorized provider journey.
