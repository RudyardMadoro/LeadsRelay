-- One Page owner across both capabilities, including disabled Pages with retained history.
CREATE TABLE facebook_page_owner (
    page_id VARCHAR(255) PRIMARY KEY,
    workspace_id UUID NOT NULL REFERENCES workspace(id)
);
INSERT INTO facebook_page_owner(page_id,workspace_id)
    SELECT external_asset_id,workspace_id FROM integration_connection WHERE provider='FACEBOOK_LEAD_ADS';

CREATE FUNCTION reserve_facebook_page() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO facebook_page_owner(page_id,workspace_id) VALUES(NEW.external_asset_id, NEW.workspace_id)
        ON CONFLICT(page_id) DO NOTHING;
    IF NOT EXISTS (SELECT 1 FROM facebook_page_owner WHERE page_id=NEW.external_asset_id AND workspace_id=NEW.workspace_id)
    THEN RAISE EXCEPTION 'Facebook Page unavailable' USING ERRCODE='23505';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER guard_facebook_page_owner
    BEFORE INSERT OR UPDATE OF provider,workspace_id,external_asset_id ON integration_connection
    FOR EACH ROW WHEN (NEW.provider IN ('FACEBOOK_LEAD_ADS','FACEBOOK_MESSENGER'))
    EXECUTE FUNCTION reserve_facebook_page();

CREATE UNIQUE INDEX uq_messenger_page ON integration_connection(external_asset_id) WHERE provider='FACEBOOK_MESSENGER';

ALTER TABLE integration_connection
    ADD COLUMN meta_app_id VARCHAR(255),
    ADD COLUMN page_picture BYTEA,
    ADD COLUMN page_picture_mime VARCHAR(100),
    ADD COLUMN connected_at TIMESTAMPTZ,
    ADD COLUMN token_expires_at TIMESTAMPTZ,
    ADD COLUMN last_outbound_at TIMESTAMPTZ,
    ADD COLUMN webhook_fields TEXT[] NOT NULL DEFAULT '{}',
    ADD COLUMN duplicate_count BIGINT NOT NULL DEFAULT 0;

-- Only one pending authorisation or encrypted short-lived selection grant per session/workspace.
CREATE TABLE messenger_authorization (
    session_hash CHAR(64) NOT NULL REFERENCES user_session(token_hash) ON DELETE CASCADE,
    workspace_id UUID NOT NULL,
    actor_id UUID NOT NULL,
    state_hash CHAR(64) NOT NULL UNIQUE,
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    grant_ciphertext TEXT,
    PRIMARY KEY(session_hash,workspace_id),
    FOREIGN KEY(workspace_id,actor_id) REFERENCES workspace_membership(workspace_id,user_id)
);
CREATE INDEX ix_messenger_authorization_expiry ON messenger_authorization(expires_at);
CREATE INDEX ix_messenger_webhook_metrics ON webhook_item(workspace_id,connection_id,state)
    WHERE provider='FACEBOOK_MESSENGER';
CREATE INDEX ix_messenger_outbound_metrics ON outbound_send(workspace_id,connection_id,state);
