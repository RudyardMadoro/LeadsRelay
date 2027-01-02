# Platform operator runbook

## Customer acquisition

After MFA, open **Customer Acquisition** for the registration funnel, campaign sources, plan selection, contact and demo requests. Review [metric definitions, workspace approval and failure recovery](PHASE_18_CUSTOMER_ACQUISITION.md). Enquiry details contain personal data. Access is audited. Configuration, retries and aggregate CSV downloads require MFA within five minutes. CRM conversations still require separate workspace permissions. Configure support and registration in platform policy and publish public plans in [Subscriptions & billing](PHASE_18_PUBLIC_PRICING.md). Follow the [release gates](PHASE_18_GO_LIVE_CHECKLIST.md) before enabling collection.

## First administrator

Use a dedicated verified LeadsRelay identity. A workspace membership is optional. A business owner is never promoted by registration. The startup runner is the only grant path. There is no HTTP grant API or built-in platform password.

1. Identify the approved user by immutable app_user.id after verifying their email and identity. The ID is also returned to that signed-in user by GET /api/auth/me. Do not accept a proposed email address as proof of ownership.
2. Configure a private random PLATFORM_MFA_ENCRYPTION_KEY of at least 32 characters before provisioning the first administrator. Keep it stable across restarts. If omitted, the existing CREDENTIAL_ENCRYPTION_KEY is used and must also meet that requirement. Do not change the effective MFA key for an existing grant without migrating its seed. If provider credentials are already encrypted, retain the existing strong key. Replacing it without a coordinated migration makes encrypted credentials unreadable.
3. Generate a unique 20-byte random secret using a trusted secret manager. Encode it as 32 uppercase Base32 characters with no separators. Enroll it in the operator's authenticator for six-digit SHA-1 TOTP with 30-second periods. Keep the provisioning secret out of shell history, logs and source control.
4. Supply PLATFORM_PROVISION_USER with that verified user's UUID and PLATFORM_PROVISION_TOTP with the seed through a protected environment for one controlled startup. The runner inserts an independent platform_admin grant, encrypts the seed, revokes prior sessions and records the grant. A repeat startup does not replace an existing seed.
5. Remove both provisioning variables and restart normally. Sign in, open **Platform administration** from the workspace chooser or profile menu and confirm password and TOTP. A platform-only account goes directly to the challenge. Codes cannot be reused. Keep clocks synchronized.
6. Provision a second approved operator for recovery. Account controls protect every platform administrator, including the actor. Emergency rotation and revocation require a controlled operations procedure with session revocation and audit. No self-service recovery is provided.

Platform reads need MFA within 30 minutes. Changes need a fresh password and code within five minutes. Reauthenticate at /platform/authenticate when prompted, then review the selected record again. Workspace sessions alone cannot authorize platform calls. An operator without explicit membership cannot open CRM leads, exports or the inbox.

## Local fixtures

Use a disposable PostgreSQL instance with no real identities. Set SPRING_PROFILES_ACTIVE=local and APP_PLATFORM_DEMO=true together. Supply PLATFORM_DEMO_PASSWORD with a unique local password at least 16 characters long, PLATFORM_DEMO_TOTP with a local authenticator seed as above and a private CREDENTIAL_ENCRYPTION_KEY. Keep OUTBOUND_DISPATCH_ENABLED=false and use Mailpit. Do not configure the provisioning variables for this path.

For just the dedicated operator, set APP_PLATFORM_DEMO_OPERATOR_ONLY=true during the first local seed. This uses the same one-time marker, creates no business or membership and records the grant in platform audit. The local fixture simulates a verified test identity. Remove both seed switches and the demo password and authenticator secret immediately after setup.

The full transactional seed runs once, refuses identity collisions and never promotes an existing user. It creates operator@example.test with no memberships, owner@example.test with four businesses, rep@example.test with one membership and waiting@example.test as a pending draft. The first three sign in with the supplied demo password. Use the local operator seed in your authenticator. Demo regional settings include South Africa and Zimbabwe. All demo identities and acceptance records are simulated test data. Disable the seed after setup.

## Controls and checks

* **Overview** shows current status within the UTC registration cohort. Businesses count provisioned workspaces, including legacy ones. Legacy registration dates use workspace creation. The monthly cards count retained self-service starts within the selected cohort. Global users count identities once, including users without a workspace. Connected channels count production connections that pass the persisted readiness checks. Adoption counts distinct businesses per provider. No raw payloads or provider credentials are returned.
* Completion is launches divided by retained self-service starts, including drafts. Pending approval counts as launched. The funnel shows reach by step. Expired drafts leave the denominator after cleanup. Trend charts show the latest 30 populated UTC dates by registration or first activation within the cohort. Country, industry and status show the largest 15 groups. No estimated history is inserted for legacy workspaces.
* **Businesses** supports name, owner, email or ID search, exact status, country and industry filters, inclusive registration dates, completion state and server sorting. Lists show 25 entries per page. Select the name for the profile, team, onboarding milestones, connection health, aggregate activity and audit trail. Profiles show up to 200 team and invitation rows and 100 recent events. Missing owner evidence is flagged. **Registrations** includes incomplete, abandoned, failed and launched applications. An inactive draft is marked abandoned after 24 hours. Failed applications can retry verification after a provisioning issue is fixed.
* **Users** shows global account state and membership summaries. Global suspension revokes every session. A membership suspension through workspace Users affects a single workspace. Suspending a business affects all its members in that workspace. The latter two do not suspend the global account.
* **Channel health** distinguishes production, test and action-required connections using persisted provider checks. **Audit logs** contains platform events. Detailed tenant activity stays in workspace audit history. Do not put customer information or credentials in reasons.
* **Platform settings** controls registration, manual approval, verification and invitation lifetimes, rate limit and support contact. Configure support before sending real mail. Verification is mandatory. The separate **Subscriptions & billing** section manages plans, contracts, billing policy, invoice adjustments and payment approvals. See [commercial operations](PHASE_16_SUBSCRIPTIONS_BILLING_ENTITLEMENTS.md#administration). An operator billing hold is independent of a workspace suspension.

### Suspension test

Sign in to the same fictional business in one browser and to the platform in a separate profile. Create a test lead. In Businesses select the active business, choose Suspend, supply a reason and confirm. Reuse the first session to request a protected operation. It should return 423 and show the status page. Select a different active business and confirm that access still works. Reactivate the suspended business with a reason. Refresh status or switch back and confirm the lead remains. Review the audit trail. Reissue pending invitations and review blocked outbound work individually.

For manual approval enable the policy before launching a new business. Confirm operational requests remain blocked in PENDING_APPROVAL. Select Approve in Businesses, record a reason and refresh the owner's status. Restore automatic activation if required.
