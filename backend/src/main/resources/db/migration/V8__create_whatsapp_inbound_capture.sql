ALTER TABLE integration_connection
    ADD COLUMN waba_id VARCHAR(255),
    ADD COLUMN business_display_number VARCHAR(100),
    ADD COLUMN api_version VARCHAR(20) NOT NULL DEFAULT 'v27.0',
    ADD COLUMN required_permissions TEXT[] NOT NULL DEFAULT '{}',
    ADD COLUMN webhook_subscribed BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN test_ready BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN production_ready BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN verified_at TIMESTAMPTZ,
    ADD COLUMN last_inbound_at TIMESTAMPTZ;

CREATE UNIQUE INDEX uq_active_whatsapp_receiving_number
    ON integration_connection(provider, external_asset_id)
    WHERE provider = 'WHATSAPP_CLOUD' AND enabled;

ALTER TABLE contact_channel_identity
    ADD COLUMN confirmation_source VARCHAR(50) NOT NULL DEFAULT 'PROVIDER_VERIFIED',
    ADD COLUMN confirmed_by UUID REFERENCES app_user(id),
    ADD COLUMN confirmed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP;

ALTER TABLE conversation
    ADD COLUMN first_touch JSONB,
    ADD COLUMN first_touch_at TIMESTAMPTZ;

UPDATE conversation
SET first_touch = jsonb_strip_nulls(jsonb_build_object(
        'channel', channel,
        'marketing_channel', marketing_channel,
        'campaign', campaign
    )),
    first_touch_at = created_at;

ALTER TABLE lead
    ADD COLUMN intake_channel VARCHAR(50),
    ADD COLUMN intake_asset_id VARCHAR(255),
    ADD COLUMN first_touch JSONB;

UPDATE lead
SET first_touch = jsonb_strip_nulls(jsonb_build_object(
        'intake_source', intake_source::text,
        'marketing_channel', marketing_channel,
        'campaign', campaign
    ));

ALTER TABLE conversation_message
    ADD COLUMN lead_id UUID,
    ADD COLUMN sender_external_id VARCHAR(255),
    ADD COLUMN reply_to_provider_message_id VARCHAR(255),
    ADD COLUMN referral JSONB,
    ADD COLUMN provider_content JSONB NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN media_id VARCHAR(255),
    ADD COLUMN media_mime_type VARCHAR(255),
    ADD COLUMN media_caption TEXT,
    ADD COLUMN media_filename VARCHAR(500),
    ADD COLUMN provider_checksum VARCHAR(255),
    ADD COLUMN media_state VARCHAR(30) NOT NULL DEFAULT 'NONE',
    ADD CONSTRAINT fk_message_lead FOREIGN KEY (workspace_id, lead_id)
        REFERENCES lead(workspace_id, id),
    ADD CONSTRAINT message_media_state_valid CHECK
        (media_state IN ('NONE','PENDING','FETCHING','RETRY_SCHEDULED','AVAILABLE','UNAVAILABLE'));

UPDATE conversation_message m
SET lead_id = c.lead_id
FROM conversation c
WHERE c.id = m.conversation_id AND c.workspace_id = m.workspace_id AND m.lead_id IS NULL;

CREATE INDEX ix_message_lead_timeline
    ON conversation_message(workspace_id, lead_id, provider_occurred_at DESC, id DESC)
    WHERE lead_id IS NOT NULL;

CREATE TABLE private_attachment (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL,
    conversation_id UUID NOT NULL,
    message_id UUID NOT NULL,
    connection_id UUID NOT NULL,
    media_id VARCHAR(255) NOT NULL,
    original_filename VARCHAR(500),
    content_type VARCHAR(255),
    size_bytes BIGINT,
    provider_checksum VARCHAR(255),
    content BYTEA,
    state VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    attempt_count INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    processing_started_at TIMESTAMPTZ,
    last_error VARCHAR(1000),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    available_at TIMESTAMPTZ,
    FOREIGN KEY (workspace_id, conversation_id) REFERENCES conversation(workspace_id, id),
    FOREIGN KEY (workspace_id, message_id) REFERENCES conversation_message(workspace_id, id),
    FOREIGN KEY (workspace_id, connection_id) REFERENCES integration_connection(workspace_id, id),
    UNIQUE (message_id),
    CONSTRAINT attachment_state_valid CHECK
        (state IN ('PENDING','FETCHING','RETRY_SCHEDULED','AVAILABLE','UNAVAILABLE')),
    CONSTRAINT attachment_content_consistent CHECK
        ((state = 'AVAILABLE' AND content IS NOT NULL AND available_at IS NOT NULL)
         OR state <> 'AVAILABLE')
);
CREATE INDEX ix_attachment_work
    ON private_attachment(state, next_attempt_at, created_at)
    WHERE state IN ('PENDING','RETRY_SCHEDULED');

CREATE TABLE inbound_review_item (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES workspace(id),
    conversation_id UUID NOT NULL,
    message_id UUID NOT NULL,
    contact_id UUID NOT NULL,
    review_type VARCHAR(50) NOT NULL,
    state VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    reason VARCHAR(1000) NOT NULL,
    candidate_contact_ids UUID[] NOT NULL DEFAULT '{}',
    selected_lead_id UUID,
    resolution_action VARCHAR(50),
    resolution_reason VARCHAR(1000),
    resolved_by UUID REFERENCES app_user(id),
    resolved_at TIMESTAMPTZ,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (workspace_id, conversation_id) REFERENCES conversation(workspace_id, id),
    FOREIGN KEY (workspace_id, message_id) REFERENCES conversation_message(workspace_id, id),
    FOREIGN KEY (workspace_id, contact_id) REFERENCES contact(workspace_id, id),
    FOREIGN KEY (workspace_id, selected_lead_id) REFERENCES lead(workspace_id, id),
    UNIQUE (message_id),
    CONSTRAINT review_type_valid CHECK
        (review_type IN ('OPPORTUNITY_AMBIGUITY','POSSIBLE_CONTACT_MATCH','CLOSED_OPPORTUNITY')),
    CONSTRAINT review_state_valid CHECK (state IN ('PENDING','RESOLVED')),
    CONSTRAINT review_resolution_consistent CHECK
        ((state = 'PENDING' AND resolved_by IS NULL AND resolved_at IS NULL)
         OR (state = 'RESOLVED' AND resolved_by IS NOT NULL AND resolved_at IS NOT NULL
             AND selected_lead_id IS NOT NULL AND resolution_action IS NOT NULL))
);
CREATE INDEX ix_inbound_review_pending
    ON inbound_review_item(workspace_id, created_at, id) WHERE state = 'PENDING';

ALTER TABLE webhook_item ADD COLUMN waba_id VARCHAR(255);

COMMENT ON COLUMN integration_connection.external_asset_id IS
    'Provider receiving asset. For WhatsApp Cloud API this is the phone number ID, never a customer number.';
COMMENT ON COLUMN integration_connection.secret_ciphertext IS
    'Server-encrypted provider credential. It is never returned by diagnostics or workspace APIs.';
COMMENT ON TABLE private_attachment IS
    'Private inbound media bytes. Every retrieval rechecks current conversation/lead access.';
COMMENT ON TABLE inbound_review_item IS
    'Atomic manager reconciliation for an inbound message whose contact or opportunity link is ambiguous.';
