# Starting a WhatsApp conversation

For [Instagram professional messaging](PHASE_12_INSTAGRAM_MESSAGING.md), the same entry points can open a linked Instagram conversation. Eligible replies use that conversation's verified account and customer identity. WhatsApp initiation and templates remain specific to WhatsApp.

## What changed

Previously the WhatsApp webhook created the identity and conversation. The reply endpoint required an existing thread and linked opportunity. The inbox sorted on customer activity alone, so a first outbound message had no useful place in the list. Consent entry also depended on an existing conversation.

The Shared Inbox, lead header, lead conversations card, lead list, contact details and **Save and start conversation** now open the same Angular dialog. A saved lead remains saved on cancellation or delivery failure. Saving a lead, checking eligibility and viewing a preview never queue a message. **Send message** is a separate action.

The existing Cloud API connector, template cache, conversation history, delivery status worker, webhook processing, access policy and activity log are shared with replies. The exact thread is available at `/inbox/{conversationId}`. The visible inbox polls every ten seconds for messages and status changes. Each representative has a separate read cursor.

## Configuration

1. Apply Flyway migration `V14__outbound_conversation_initiation.sql` through normal backend startup. This adds optional country codes, initiator and recipient evidence, withdrawal time, template fingerprints and lookup indexes. It permits a null opportunity on a contact-only send. Legacy consent is associated with its conversation participant where available.
2. Use the existing [Cloud API connection setup](phase-08-whatsapp-cloud-api.md). Configure `META_APP_ID`, `META_APP_SECRET`, `META_WEBHOOK_VERIFY_TOKEN`, `META_APP_ENVIRONMENT` and a deployment-specific `CREDENTIAL_ENCRYPTION_KEY`. Keep secrets server-side. The connector uses the project's configured `META_API_VERSION`.
3. In Connections, verify each WhatsApp Business Account (WABA) and phone number ID with a token granted `whatsapp_business_management` and `whatsapp_business_messaging`. Confirm the subscription to `messages` on the public HTTPS callback `/api/webhooks/meta/whatsapp`. Production readiness requires the existing production approval step.
4. Provide a supported, approved utility or marketing template and language on the sending WABA. The composer supports text headers, body, footer, quick replies, phone buttons and static URLs or a single dynamic URL suffix. Media headers, authentication and other unsupported components are blocked. Named fields can autofill. For positional fields, choose a source explicitly or type the value.
5. Leave `OUTBOUND_DISPATCH_ENABLED=false` until the environment and recipients are ready. Both `WEBHOOK_WORKER_ENABLED=true` and `OUTBOUND_DISPATCH_ENABLED=true` are required for actual dispatch. The [outbound runbook](phase-09-whatsapp-outbound-pilot.md) covers retry settings and pausing. The service window is capped at 24 hours. Changing the global dispatch switch also affects previously queued replies.
6. Optionally set `workspace.default_country_code` to an ISO two-letter region in workspace provisioning. A contact's stored country or phone country takes priority. Without either, select a country for local numbers. International numbers with a plus sign work independently. The parser checks numbering rules and cannot verify whether a customer has WhatsApp.

## Access and delivery

- Initiation requires sales data permission and the existing lead or contact scope. Reporting viewers cannot send. Representatives use the existing claim workflow before working on queued leads outside their assignment. Only sales-enabled workspace administrators can access contacts with no leads under the current policy.
- The workspace is the business boundary for WhatsApp consent. Record the source, purpose, evidence time and reference only when permission was actually obtained. A lead form, assignment, inbound service window or phone number alone never grants template permission. Utility-only permission excludes marketing. A withdrawal applies across relevant opportunities and business numbers for the same recipient. A new permission after opt-out requires sales management access.
- Use the contact's primary phone or another verified WhatsApp identity. Replacing a primary number preserves its history and prevents further dispatch to the replaced identity. Consent does not transfer to the new number.
- A thread belongs to the sending connection and recipient. Opening the dialog does not create a conversation. A successful send request commits the identity, thread if needed, message, audit and queue intent together. The webhook takes the same recipient lock. A new identity is provisional until confirmed by inbound provider evidence.
- If two agents start simultaneously, the first creates the thread. The second refreshes and reviews it. Reusing an unchanged client request key returns the original send. No stage, attribution, owner or collaborator changes are made by initiation.
- A conflict never automatically moves the history. For the same contact, an authorised manager can review the opportunity, enter a reason and explicitly link the thread. This changes who can access the entire history and is saved independently from sending. Resolve pending inbound reviews in the existing review queue. Conflicting contact identities block initiation and require reconciliation. Closed opportunity replies follow the existing review rules.
- The worker refreshes template metadata and rechecks access, connection, recipient, consent, window and template version before dispatch. **Accepted** means Meta returned an identifier. **Sent**, **Delivered** and **Read** reflect webhook evidence. **Uncertain** requires checking the thread and provider evidence before any separate send. The worker does not automatically resend uncertain requests.
- Only qualifying inbound customer messages open the free-form window. Template sends, system messages, delivery events and read receipts do not. See the [WhatsApp Business Messaging Policy](https://business.whatsapp.com/policy) for the provider's requirements.

## API and implementation map

All application paths below are relative to `/api/workspaces/{wid}`. Each request checks the authenticated membership. The client submits the selected contact, optional lead, channel, selected connection and displayed phone. The backend resolves the contact and asset again before queueing.

| Method and path | Purpose |
| --- | --- |
| `GET /inbox/recipients` | Search eligible records using `search`, `page`, `size` and optional `contactId` |
| `GET /inbox/countries` | Supported phone regions |
| `POST /inbox/resolve` | Return recipient, eligible numbers, approved template metadata, existing thread or conflict, window and consent |
| `PATCH /inbox/recipients/{contactId}/phone` | Validate and change the primary phone |
| `POST /inbox/recipients/{contactId}/consent` | Append documented permission or withdrawal |
| `POST /inbox/initiate` | Send an explicit draft using `Idempotency-Key` and return HTTP 202 with conversation ID, send ID and state |
| `GET /inbox?leadId=…` | List authorised conversations on a lead, ordered by latest message |
| `POST /inbox/{id}/link` | Explicit manager link with a reason and optional previous-link check |
| `POST /leads` | Optionally save documented consent alongside manual intake |
| `GET /inbox/{id}/reply-eligibility`, `POST /inbox/{id}/replies`, `POST /inbox/{id}/messaging-preferences` | Existing shared reply, template and consent paths |

The Angular entry points share `ConversationLauncherComponent`, `StartConversationDialogComponent`, `RecipientSearchComponent`, `TemplateComposerComponent`, `ConsentFormComponent` and `StartConversationApi`. The backend uses `ConversationInitiationController`, `ConversationInitiationService`, `RecipientDirectory`, `RecipientPhone` and `MessagingConsentService`. The existing lead and integration controllers and services, `WhatsAppOutboundService`, `WhatsAppService` and `MetaGraphClient` implement the common persistence and provider paths.

## Manual checks

Use a separate test workspace and an authorised, consenting test handset. Do not test with real customers. Steps involving live receipt or delivery require an actual Meta test asset. The automated suites use mock or loopback providers.

1. Sign in as an assigned sales representative. Add a lead with a local phone and no consent. Choose **Save and start conversation**. Check preselection, country prompt and the disabled send action. Cancel and reload. Confirm the saved lead remains and the conversations card is empty.
2. Start from the lead header or card. Correct the phone if needed, verify the international number and record documented test permission with its purpose and source. Confirm that no free-form message can be sent before an inbound message.
3. Go to the Shared Inbox, switch to an empty filter and try both entry points. Search by company, email, phone and service. Open the contact from Contacts and verify that multiple opportunities require an explicit choice. Check the messaging shortcut on the lead list too.
4. In the configured test environment, select the correct business number and approved template language. Check the live preview and mandatory variables. Click **Send message** once. Verify the exact selected conversation, outbound bubble and actual queue or provider state. Reload its URL and confirm the same history.
5. Check the lead activity, conversation preview, owner, collaborators, original intake source and stage. Reopen the initiation dialog and use **Open existing conversation**. Verify no new thread appeared. Select a different opportunity for the same number and confirm the conflict blocks sending.
6. After test provider acceptance, verify the waiting banner. Delivery and read callbacks alone must leave free-form disabled. Reply from the test handset. Verify the same contact and opportunity, inbox activity, unread indication for another authorised representative and automatic composer update.
7. Transfer the lead without retaining the prior owner. Confirm the new owner can see the first message and the prior owner loses access. Test a withdrawal on the test number and confirm it blocks messaging from another business number. Check a separate workspace cannot access the deep link.
8. Use automated tests for concurrent submissions, the exact expiry boundary, credential failures, queued consent withdrawal, repeated callbacks and ambiguous network outcomes. Avoid forcing provider failures against a live account.

## Verification commands

Run `mvn verify` from `backend` with Java 21 and Docker available. The integration tests use disposable PostgreSQL containers. Run `npm run lint`, `npm run build` and `npm test` from `frontend` with Chrome available. The routed Angular tests exercise the screens with mocked HTTP. The Spring tests exercise the REST endpoints, PostgreSQL, dispatch and signed webhooks with a mocked Graph client. Live WABA verification remains separate.
