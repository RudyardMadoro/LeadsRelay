CREATE TYPE integration_environment AS ENUM ('FIXTURE','SANDBOX','PRODUCTION');
CREATE TYPE integration_state AS ENUM ('PENDING','PROCESSING','COMPLETED','RETRY_SCHEDULED','QUARANTINED');
CREATE TYPE message_direction AS ENUM ('INBOUND','OUTBOUND');

CREATE TABLE integration_connection (
 id UUID PRIMARY KEY DEFAULT gen_random_uuid(), workspace_id UUID NOT NULL REFERENCES workspace(id),
 provider VARCHAR(50) NOT NULL, app_environment VARCHAR(100) NOT NULL, environment integration_environment NOT NULL,
 external_asset_id VARCHAR(255) NOT NULL, display_name VARCHAR(200) NOT NULL, enabled BOOLEAN NOT NULL DEFAULT TRUE,
 verification_state VARCHAR(50) NOT NULL DEFAULT 'VERIFIED', secret_ciphertext TEXT NOT NULL,
 created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 last_receipt_at TIMESTAMPTZ, last_success_at TIMESTAMPTZ, latest_error VARCHAR(1000),
 UNIQUE(provider,app_environment,external_asset_id), UNIQUE(workspace_id,id)
);

CREATE TABLE contact_channel_identity (
 id UUID PRIMARY KEY DEFAULT gen_random_uuid(), workspace_id UUID NOT NULL, connection_id UUID NOT NULL,
 contact_id UUID NOT NULL, external_participant_id VARCHAR(255) NOT NULL, verified BOOLEAN NOT NULL DEFAULT TRUE,
 created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY(workspace_id,connection_id) REFERENCES integration_connection(workspace_id,id),
 FOREIGN KEY(workspace_id,contact_id) REFERENCES contact(workspace_id,id),
 UNIQUE(connection_id,external_participant_id), UNIQUE(workspace_id,id)
);

CREATE TABLE conversation (
 id UUID PRIMARY KEY DEFAULT gen_random_uuid(), workspace_id UUID NOT NULL, connection_id UUID NOT NULL,
 channel VARCHAR(50) NOT NULL, external_thread_id VARCHAR(255) NOT NULL, external_participant_id VARCHAR(255) NOT NULL,
 contact_id UUID, lead_id UUID, link_state VARCHAR(30) NOT NULL DEFAULT 'UNLINKED', link_reason VARCHAR(1000),
 marketing_channel VARCHAR(100), campaign VARCHAR(200), latest_customer_at TIMESTAMPTZ,
 created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY(workspace_id,connection_id) REFERENCES integration_connection(workspace_id,id),
 FOREIGN KEY(workspace_id,contact_id) REFERENCES contact(workspace_id,id),
 FOREIGN KEY(workspace_id,lead_id) REFERENCES lead(workspace_id,id),
 UNIQUE(connection_id,external_thread_id), UNIQUE(workspace_id,id)
);
CREATE INDEX ix_conversation_inbox ON conversation(workspace_id,latest_customer_at DESC,id DESC);

CREATE TABLE conversation_message (
 id UUID PRIMARY KEY DEFAULT gen_random_uuid(), workspace_id UUID NOT NULL, conversation_id UUID NOT NULL,
 connection_id UUID NOT NULL, provider VARCHAR(50) NOT NULL, provider_message_id VARCHAR(255) NOT NULL,
 direction message_direction NOT NULL, content_type VARCHAR(50) NOT NULL, body TEXT,
 unavailable_attachment BOOLEAN NOT NULL DEFAULT FALSE, provider_occurred_at TIMESTAMPTZ NOT NULL,
 received_at TIMESTAMPTZ NOT NULL, rep_membership_id UUID, delivery_state VARCHAR(30),
 created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY(workspace_id,conversation_id) REFERENCES conversation(workspace_id,id),
 FOREIGN KEY(workspace_id,connection_id) REFERENCES integration_connection(workspace_id,id),
 FOREIGN KEY(workspace_id,rep_membership_id) REFERENCES workspace_membership(workspace_id,id),
 UNIQUE(connection_id,provider_message_id), UNIQUE(workspace_id,id)
);
CREATE INDEX ix_message_history ON conversation_message(workspace_id,conversation_id,provider_occurred_at DESC,id DESC);

CREATE TABLE conversation_read_state (
 workspace_id UUID NOT NULL, conversation_id UUID NOT NULL, membership_id UUID NOT NULL,
 last_read_received_at TIMESTAMPTZ NOT NULL, updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY(conversation_id,membership_id),
 FOREIGN KEY(workspace_id,conversation_id) REFERENCES conversation(workspace_id,id),
 FOREIGN KEY(workspace_id,membership_id) REFERENCES workspace_membership(workspace_id,id)
);

CREATE TABLE webhook_receipt (
 id UUID PRIMARY KEY DEFAULT gen_random_uuid(), provider VARCHAR(50) NOT NULL, app_environment VARCHAR(100) NOT NULL,
 payload JSONB NOT NULL, payload_sha256 CHAR(64) NOT NULL, received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 expires_at TIMESTAMPTZ NOT NULL DEFAULT (CURRENT_TIMESTAMP + interval '30 days')
);
CREATE TABLE webhook_item (
 id UUID PRIMARY KEY DEFAULT gen_random_uuid(), receipt_id UUID NOT NULL REFERENCES webhook_receipt(id),
 connection_id UUID, workspace_id UUID, provider VARCHAR(50) NOT NULL, external_asset_id VARCHAR(255),
 deduplication_key VARCHAR(500) NOT NULL, item_payload JSONB NOT NULL, state integration_state NOT NULL DEFAULT 'PENDING',
 attempt_count INT NOT NULL DEFAULT 0, next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 processing_started_at TIMESTAMPTZ, completed_at TIMESTAMPTZ, failure_reason VARCHAR(1000),
 provider_occurred_at TIMESTAMPTZ, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY(workspace_id,connection_id) REFERENCES integration_connection(workspace_id,id),
 UNIQUE(provider,deduplication_key)
);
CREATE INDEX ix_webhook_work ON webhook_item(state,next_attempt_at,created_at);

CREATE TABLE webhook_replay_audit (
 id UUID PRIMARY KEY DEFAULT gen_random_uuid(), webhook_item_id UUID NOT NULL REFERENCES webhook_item(id),
 workspace_id UUID NOT NULL REFERENCES workspace(id), actor_user_id UUID NOT NULL REFERENCES app_user(id),
 reason VARCHAR(1000) NOT NULL, requested_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 outcome VARCHAR(50) NOT NULL
);

ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'CUSTOMER_MESSAGE_RECEIVED';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'CONVERSATION_LINKED';

COMMENT ON COLUMN webhook_receipt.payload IS 'Verified recovery payload; never returned by routine APIs and removed by retention.';
COMMENT ON COLUMN integration_connection.secret_ciphertext IS 'Protected connector secret; local fixture may use an environment-resolved value.';
