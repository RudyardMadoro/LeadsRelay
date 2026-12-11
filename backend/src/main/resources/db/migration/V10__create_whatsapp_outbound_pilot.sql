CREATE TYPE outbound_send_state AS ENUM (
    'QUEUED', 'RETRY_SCHEDULED', 'DISPATCHING', 'ACCEPTED', 'SENT',
    'DELIVERED', 'READ', 'FAILED', 'UNCERTAIN', 'BLOCKED', 'CANCELLED'
);
CREATE TYPE outbound_message_kind AS ENUM ('FREE_FORM', 'TEMPLATE');

CREATE TABLE whatsapp_template_cache (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL,
    connection_id UUID NOT NULL,
    provider_template_id VARCHAR(255) NOT NULL,
    name VARCHAR(512) NOT NULL,
    language VARCHAR(50) NOT NULL,
    category VARCHAR(30) NOT NULL,
    status VARCHAR(40) NOT NULL,
    parameter_format VARCHAR(20) NOT NULL DEFAULT 'POSITIONAL',
    components JSONB NOT NULL,
    supported BOOLEAN NOT NULL,
    unsupported_reason VARCHAR(1000),
    synced_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (workspace_id, connection_id)
        REFERENCES integration_connection(workspace_id, id),
    UNIQUE (connection_id, name, language),
    UNIQUE (workspace_id, id)
);

CREATE TABLE contact_messaging_preference_event (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL,
    contact_id UUID NOT NULL,
    connection_id UUID,
    conversation_id UUID,
    message_id UUID,
    preference VARCHAR(20) NOT NULL,
    scope VARCHAR(30) NOT NULL,
    source VARCHAR(50) NOT NULL,
    evidence_at TIMESTAMPTZ NOT NULL,
    actor_user_id UUID,
    reason VARCHAR(1000),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (workspace_id, contact_id) REFERENCES contact(workspace_id, id),
    FOREIGN KEY (workspace_id, connection_id) REFERENCES integration_connection(workspace_id, id),
    FOREIGN KEY (workspace_id, conversation_id) REFERENCES conversation(workspace_id, id),
    FOREIGN KEY (workspace_id, message_id) REFERENCES conversation_message(workspace_id, id),
    FOREIGN KEY (actor_user_id) REFERENCES app_user(id),
    CONSTRAINT contact_preference_value_valid CHECK (preference IN ('OPT_IN', 'OPT_OUT')),
    CONSTRAINT contact_preference_scope_valid CHECK (scope IN ('WHATSAPP_SERVICE', 'WHATSAPP_MARKETING', 'WHATSAPP_ALL')),
    CONSTRAINT contact_preference_source_valid CHECK (source IN ('INBOUND_CUSTOMER_MESSAGE', 'INBOUND_KEYWORD', 'STAFF_RECORDED'))
);
CREATE UNIQUE INDEX uq_contact_preference_message
    ON contact_messaging_preference_event(message_id, preference, scope)
    WHERE message_id IS NOT NULL;
CREATE INDEX ix_contact_preference_effective
    ON contact_messaging_preference_event(workspace_id, contact_id, evidence_at DESC, created_at DESC);

CREATE TABLE outbound_send (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL,
    conversation_id UUID NOT NULL,
    connection_id UUID NOT NULL,
    lead_id UUID NOT NULL,
    contact_id UUID NOT NULL,
    rep_membership_id UUID NOT NULL,
    client_request_id VARCHAR(120) NOT NULL,
    request_fingerprint CHAR(64) NOT NULL,
    correlation_id UUID NOT NULL,
    kind outbound_message_kind NOT NULL,
    body TEXT,
    template_name VARCHAR(512),
    template_language VARCHAR(50),
    template_category VARCHAR(30),
    template_parameters JSONB NOT NULL DEFAULT '{}'::jsonb,
    rendered_preview TEXT,
    state outbound_send_state NOT NULL DEFAULT 'QUEUED',
    attempt_count INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    dispatch_started_at TIMESTAMPTZ,
    provider_message_id VARCHAR(255),
    provider_accepted_at TIMESTAMPTZ,
    provider_status_at TIMESTAMPTZ,
    failure_code VARCHAR(100),
    failure_reason VARCHAR(1000),
    review_required BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0,
    FOREIGN KEY (workspace_id, conversation_id) REFERENCES conversation(workspace_id, id),
    FOREIGN KEY (workspace_id, connection_id) REFERENCES integration_connection(workspace_id, id),
    FOREIGN KEY (workspace_id, lead_id) REFERENCES lead(workspace_id, id),
    FOREIGN KEY (workspace_id, contact_id) REFERENCES contact(workspace_id, id),
    FOREIGN KEY (workspace_id, rep_membership_id) REFERENCES workspace_membership(workspace_id, id),
    UNIQUE (workspace_id, client_request_id),
    UNIQUE (correlation_id),
    UNIQUE (workspace_id, id),
    CONSTRAINT outbound_content_valid CHECK (
        (kind = 'FREE_FORM' AND body IS NOT NULL AND template_name IS NULL)
        OR (kind = 'TEMPLATE' AND body IS NULL AND template_name IS NOT NULL AND template_language IS NOT NULL)
    )
);
CREATE UNIQUE INDEX uq_outbound_provider_message
    ON outbound_send(connection_id, provider_message_id)
    WHERE provider_message_id IS NOT NULL;
CREATE INDEX ix_outbound_send_work
    ON outbound_send(state, next_attempt_at, created_at)
    WHERE state IN ('QUEUED', 'RETRY_SCHEDULED');

ALTER TABLE conversation_message
    ADD COLUMN outbound_send_id UUID,
    ADD CONSTRAINT fk_conversation_message_outbound_send
        FOREIGN KEY (workspace_id, outbound_send_id) REFERENCES outbound_send(workspace_id, id);
CREATE UNIQUE INDEX uq_conversation_message_outbound_send
    ON conversation_message(outbound_send_id) WHERE outbound_send_id IS NOT NULL;

CREATE TABLE outbound_status_update (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL,
    connection_id UUID NOT NULL,
    outbound_send_id UUID,
    provider_message_id VARCHAR(255) NOT NULL,
    correlation_id UUID,
    status VARCHAR(30) NOT NULL,
    provider_occurred_at TIMESTAMPTZ NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    failure_code VARCHAR(100),
    failure_reason VARCHAR(1000),
    matched_at TIMESTAMPTZ,
    FOREIGN KEY (workspace_id, connection_id) REFERENCES integration_connection(workspace_id, id),
    FOREIGN KEY (workspace_id, outbound_send_id) REFERENCES outbound_send(workspace_id, id),
    UNIQUE (connection_id, provider_message_id, status, provider_occurred_at)
);
CREATE INDEX ix_outbound_status_unmatched
    ON outbound_status_update(connection_id, provider_message_id, correlation_id)
    WHERE outbound_send_id IS NULL;

ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'OUTBOUND_MESSAGE_QUEUED';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'OUTBOUND_MESSAGE_STATUS';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'MESSAGING_PREFERENCE_CHANGED';

COMMENT ON TABLE outbound_send IS
    'Durable idempotent WhatsApp send intents. DISPATCHING recovery becomes UNCERTAIN and is never automatically resent.';
COMMENT ON COLUMN outbound_send.correlation_id IS
    'Opaque, non-customer correlation returned in Meta status webhooks as biz_opaque_callback_data.';
COMMENT ON TABLE outbound_status_update IS
    'Provider status evidence retained independently so callbacks can precede persistence of a send response.';
