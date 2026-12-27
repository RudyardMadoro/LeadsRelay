-- A Page-scoped identity is a means of contact in its own right.
ALTER TABLE contact
    ADD COLUMN channel_only boolean NOT NULL DEFAULT false,
    DROP CONSTRAINT contact_method_present,
    ADD CONSTRAINT contact_method_present CHECK (email IS NOT NULL OR phone IS NOT NULL OR channel_only);

-- V7 already enforces (connection_id, external_participant_id) and
-- (connection_id, external_thread_id). A Messenger connection owns one Page.
ALTER TABLE contact_channel_identity
    ADD COLUMN display_name varchar(200),
    ADD COLUMN profile_state varchar(20),
    ADD COLUMN profile_picture bytea,
    ADD COLUMN picture_mime varchar(100),
    ADD COLUMN first_interaction_at timestamptz,
    ADD COLUMN last_interaction_at timestamptz;
CREATE INDEX ix_profile_lookup ON contact_channel_identity(created_at) WHERE profile_state='PENDING';

ALTER TABLE conversation_message
    ADD COLUMN recipient_external_id varchar(255),
    ADD COLUMN external_reply boolean NOT NULL DEFAULT false;

-- Preserve every existing single attachment and allow multiple per message.
ALTER TABLE private_attachment
    DROP CONSTRAINT private_attachment_message_id_key,
    ADD CONSTRAINT uq_attachment_part UNIQUE (message_id, media_id),
    ADD COLUMN download_ciphertext text,
    ADD COLUMN media_kind varchar(32);

CREATE INDEX ix_conversation_connection ON conversation(workspace_id,connection_id);
