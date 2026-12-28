-- Connection ownership survives disconnect. Reserve the linked Page across all three capabilities.
ALTER TABLE integration_connection
    ADD COLUMN instagram_username varchar(100),
    ADD COLUMN instagram_account_type varchar(50),
    ADD COLUMN linked_page_id varchar(255),
    ADD COLUMN linked_page_name varchar(255),
    ADD CONSTRAINT instagram_page_required CHECK (provider <> 'INSTAGRAM' OR linked_page_id IS NOT NULL);
CREATE UNIQUE INDEX uq_instagram_account ON integration_connection(external_asset_id) WHERE provider='INSTAGRAM';

CREATE FUNCTION reserve_instagram_page() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO facebook_page_owner(page_id, workspace_id) VALUES(NEW.linked_page_id, NEW.workspace_id)
        ON CONFLICT(page_id) DO NOTHING;
    IF NOT EXISTS (SELECT 1 FROM facebook_page_owner WHERE page_id=NEW.linked_page_id AND workspace_id=NEW.workspace_id)
    THEN RAISE EXCEPTION 'Linked Page unavailable' USING ERRCODE='23505';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER guard_instagram_page_owner
    BEFORE INSERT OR UPDATE OF provider,workspace_id,linked_page_id ON integration_connection
    FOR EACH ROW WHEN (NEW.provider='INSTAGRAM') EXECUTE FUNCTION reserve_instagram_page();

CREATE TABLE instagram_authorization (
    session_hash char(64) NOT NULL REFERENCES user_session(token_hash) ON DELETE CASCADE,
    workspace_id uuid NOT NULL,
    actor_id uuid NOT NULL,
    state_hash char(64) NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    consumed_at timestamptz,
    grant_ciphertext text,
    PRIMARY KEY(session_hash,workspace_id),
    FOREIGN KEY(workspace_id,actor_id) REFERENCES workspace_membership(workspace_id,user_id)
);
CREATE INDEX ix_instagram_authorization_expiry ON instagram_authorization(expires_at);
CREATE INDEX ix_instagram_webhook_metrics ON webhook_item(workspace_id,connection_id,state) WHERE provider='INSTAGRAM';

-- A typed handle is a contact detail only. It confers neither identity nor permission to send.
ALTER TABLE contact ADD COLUMN instagram_username varchar(30),
    DROP CONSTRAINT contact_method_present,
    ADD CONSTRAINT contact_method_present CHECK (email IS NOT NULL OR phone IS NOT NULL OR channel_only OR instagram_username IS NOT NULL);
ALTER TABLE contact_channel_identity ADD COLUMN username varchar(100);
ALTER TABLE conversation ADD COLUMN provider_conversation_id varchar(255);
ALTER TABLE conversation_message
    ADD COLUMN content_state varchar(30) NOT NULL DEFAULT 'AVAILABLE',
    ADD COLUMN reaction varchar(64),
    ADD COLUMN edited_at timestamptz,
    ADD COLUMN reference_id varchar(255),
    ADD CONSTRAINT message_content_state_valid CHECK (content_state IN
        ('AVAILABLE','PROCESSING','UNSUPPORTED','EXPIRED','DELETED','UNAVAILABLE','RETRIEVAL_FAILED'));
ALTER TABLE private_attachment
    ADD COLUMN provider_attachment_id varchar(255),
    ADD COLUMN expires_at timestamptz,
    DROP CONSTRAINT attachment_state_valid,
    ADD CONSTRAINT attachment_state_valid CHECK (state IN
        ('PENDING','FETCHING','RETRY_SCHEDULED','AVAILABLE','UNAVAILABLE','EXPIRED','UNSUPPORTED','RETRIEVAL_FAILED'));
CREATE INDEX ix_instagram_media_failures ON private_attachment(workspace_id,connection_id)
    WHERE state IN ('UNAVAILABLE','RETRIEVAL_FAILED','EXPIRED');

-- Changes can precede a DM or the Send API response. No contact, thread or lead is required.
CREATE TABLE instagram_message_update (
    workspace_id uuid NOT NULL,
    connection_id uuid NOT NULL,
    participant_id varchar(255) NOT NULL,
    mid varchar(255) NOT NULL,
    deleted boolean NOT NULL DEFAULT false,
    edited_at timestamptz,
    edit_number int NOT NULL DEFAULT 0,
    edit_ciphertext text,
    reaction_at timestamptz,
    reaction varchar(64),
    PRIMARY KEY(connection_id,participant_id,mid),
    FOREIGN KEY(workspace_id,connection_id) REFERENCES integration_connection(workspace_id,id)
);
ALTER TABLE outbound_send ADD COLUMN linked_page_id varchar(255);
ALTER TABLE contact_messaging_preference_event
    DROP CONSTRAINT contact_preference_scope_valid,
    ADD CONSTRAINT contact_preference_scope_valid CHECK (scope IN (
        'WHATSAPP_SERVICE','WHATSAPP_MARKETING','WHATSAPP_ALL','WHATSAPP_UTILITY','MESSENGER_ALL','INSTAGRAM_ALL')),
    ADD CONSTRAINT instagram_preference_scoped CHECK (
        scope <> 'INSTAGRAM_ALL' OR (connection_id IS NOT NULL AND conversation_id IS NOT NULL AND recipient_phone IS NULL));
CREATE INDEX ix_instagram_preference ON contact_messaging_preference_event
    (workspace_id, connection_id, conversation_id, evidence_at DESC) WHERE scope='INSTAGRAM_ALL';
