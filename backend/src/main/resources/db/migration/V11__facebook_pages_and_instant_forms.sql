ALTER TABLE integration_connection
    ADD COLUMN facebook_authorized_by UUID REFERENCES app_user(id),
    ADD COLUMN last_failure_at TIMESTAMPTZ;

CREATE UNIQUE INDEX uq_facebook_page_owner
    ON integration_connection (external_asset_id)
    WHERE provider = 'FACEBOOK_LEAD_ADS';

CREATE TABLE facebook_instant_form (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES workspace(id),
    connection_id UUID NOT NULL,
    external_form_id VARCHAR(255) NOT NULL,
    name VARCHAR(500) NOT NULL,
    provider_status VARCHAR(64) NOT NULL,
    available BOOLEAN NOT NULL DEFAULT TRUE,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    questions JSONB NOT NULL CHECK (jsonb_typeof(questions) = 'array'),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (workspace_id, connection_id) REFERENCES integration_connection(workspace_id, id),
    UNIQUE (workspace_id, connection_id, external_form_id),
    UNIQUE (workspace_id, id)
);
CREATE INDEX ix_facebook_instant_forms
    ON facebook_instant_form (workspace_id, connection_id, provider_status, name);
