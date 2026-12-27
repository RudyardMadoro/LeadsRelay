-- Preserve the original Page and recipient when a conversation is relinked or its authorisation changes.
ALTER TABLE outbound_send ADD COLUMN recipient_external_id varchar(255),
                          ADD COLUMN sending_asset_id varchar(255);
ALTER TABLE outbound_status_update ADD COLUMN recipient_external_id varchar(255);
-- A receipt can precede the echo that first identifies the Page thread.
-- Keep the high-water marks without creating a customer, lead or conversation.
CREATE TABLE messenger_receipt_watermark (
    workspace_id uuid NOT NULL,
    connection_id uuid NOT NULL,
    recipient_external_id varchar(255) NOT NULL,
    delivered_through timestamptz,
    read_through timestamptz,
    PRIMARY KEY (connection_id,recipient_external_id),
    FOREIGN KEY (workspace_id,connection_id) REFERENCES integration_connection(workspace_id,id)
);

ALTER TABLE contact_messaging_preference_event
    DROP CONSTRAINT contact_preference_scope_valid,
    ADD CONSTRAINT contact_preference_scope_valid CHECK (scope IN (
        'WHATSAPP_SERVICE','WHATSAPP_MARKETING','WHATSAPP_ALL','WHATSAPP_UTILITY','MESSENGER_ALL')),
    ADD CONSTRAINT messenger_preference_scoped CHECK (
        scope <> 'MESSENGER_ALL' OR (connection_id IS NOT NULL AND conversation_id IS NOT NULL AND recipient_phone IS NULL));
CREATE INDEX ix_messenger_preference ON contact_messaging_preference_event
    (workspace_id, connection_id, conversation_id, evidence_at DESC) WHERE scope='MESSENGER_ALL';
CREATE INDEX ix_messenger_outbound_receipt ON conversation_message(workspace_id,conversation_id,provider_occurred_at)
    WHERE direction='OUTBOUND' AND provider='FACEBOOK_MESSENGER';

COMMENT ON TABLE outbound_send IS 'Durable idempotent messaging intents. An abandoned dispatch becomes uncertain and cannot be resent automatically.';
COMMENT ON COLUMN outbound_send.correlation_id IS 'Opaque correlation for WhatsApp callback data and Messenger echo metadata.';
COMMENT ON COLUMN outbound_send.recipient_external_id IS 'Immutable recipient snapshot scoped to this workspace, provider and sending asset.';
