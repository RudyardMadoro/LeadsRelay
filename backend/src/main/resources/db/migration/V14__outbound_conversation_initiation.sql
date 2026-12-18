ALTER TABLE workspace ADD COLUMN default_country_code varchar(2);
ALTER TABLE contact ADD COLUMN country_code varchar(2);

ALTER TABLE conversation
    ADD COLUMN initiated_by uuid REFERENCES app_user(id);
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'CONVERSATION_INITIATED';

-- A contact without an opportunity can be messaged by an authorised workspace
-- administrator. Keep the contact, workspace, conversation and sender required.
ALTER TABLE outbound_send
    ALTER COLUMN lead_id DROP NOT NULL,
    ADD COLUMN recipient_phone varchar(255),
    ADD COLUMN template_fingerprint char(64);

ALTER TABLE contact_messaging_preference_event
    ADD COLUMN recipient_phone varchar(255),
    ADD COLUMN withdrawn_at timestamptz,
    DROP CONSTRAINT contact_preference_source_valid,
    ADD CONSTRAINT contact_preference_source_valid CHECK (source IN (
        'INBOUND_CUSTOMER_MESSAGE','INBOUND_KEYWORD','STAFF_RECORDED','WHATSAPP_PROVIDER',
        'WEBSITE','FACEBOOK','TELEPHONE','IN_PERSON','WRITTEN','EXISTING_CUSTOMER','OTHER')),
    DROP CONSTRAINT contact_preference_scope_valid,
    ADD CONSTRAINT contact_preference_scope_valid CHECK (scope IN (
        'WHATSAPP_SERVICE','WHATSAPP_MARKETING','WHATSAPP_ALL','WHATSAPP_UTILITY'));

-- Preserve existing evidence without transferring permission to a new phone.
UPDATE contact_messaging_preference_event p
SET recipient_phone = c.external_participant_id
FROM conversation c WHERE c.workspace_id=p.workspace_id AND c.id=p.conversation_id;
UPDATE contact_messaging_preference_event SET withdrawn_at=evidence_at WHERE preference='OPT_OUT';

CREATE INDEX ix_preference_phone ON contact_messaging_preference_event
    (workspace_id, recipient_phone, scope, evidence_at DESC) WHERE recipient_phone IS NOT NULL;
CREATE INDEX ix_conversation_lead ON conversation(workspace_id,lead_id);
CREATE INDEX ix_channel_contact ON contact_channel_identity(workspace_id,contact_id);
CREATE INDEX ix_lead_contact ON lead(workspace_id,contact_id);
CREATE INDEX ix_inbound_read ON conversation_message(workspace_id,conversation_id,received_at DESC)
    WHERE direction='INBOUND';
