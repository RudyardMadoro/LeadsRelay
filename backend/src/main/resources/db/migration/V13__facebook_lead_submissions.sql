-- Automated intake has a service actor. Keep human creators on all previous records.
ALTER TABLE contact ALTER COLUMN created_by DROP NOT NULL;
ALTER TABLE lead ALTER COLUMN created_by DROP NOT NULL;
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'FACEBOOK_FORM_SUBMITTED';

ALTER TABLE webhook_item ADD CONSTRAINT uq_webhook_workspace_item UNIQUE (workspace_id,id);
CREATE TABLE facebook_lead_submission (
    id UUID PRIMARY KEY,
    workspace_id UUID NOT NULL REFERENCES workspace(id),
    connection_id UUID NOT NULL,
    page_id VARCHAR(255) NOT NULL,
    external_lead_id VARCHAR(255) NOT NULL,
    external_form_id VARCHAR(255),
    form_name VARCHAR(500),
    status VARCHAR(32) NOT NULL DEFAULT 'RECEIVED'
        CHECK (status IN ('RECEIVED','RETRIEVING','RETRIEVED','PROCESSING','RETRY_SCHEDULED','REVIEW_REQUIRED','COMPLETED','DISMISSED')),
    previous_status VARCHAR(32),
    received_at TIMESTAMPTZ NOT NULL,
    submitted_at TIMESTAMPTZ,
    retrieved_at TIMESTAMPTZ,
    processed_at TIMESTAMPTZ,
    last_attempt_at TIMESTAMPTZ,
    retrieval_attempts INTEGER NOT NULL DEFAULT 0,
    processing_attempts INTEGER NOT NULL DEFAULT 0,
    failure_category VARCHAR(80),
    failure_reason VARCHAR(1000),
    mapping_version_id UUID,
    raw_ciphertext TEXT,
    answers JSONB NOT NULL DEFAULT '{}',
    answer_errors JSONB NOT NULL DEFAULT '[]',
    disclaimer_responses JSONB NOT NULL DEFAULT '[]',
    mapped_values JSONB NOT NULL DEFAULT '{}',
    validation_errors JSONB NOT NULL DEFAULT '[]',
    attribution JSONB NOT NULL DEFAULT '{}',
    resolution JSONB NOT NULL DEFAULT '{}',
    resolved_by UUID REFERENCES app_user(id),
    resolved_at TIMESTAMPTZ,
    resolution_reason VARCHAR(1000),
    contact_id UUID,
    lead_id UUID,
    version BIGINT NOT NULL DEFAULT 0,
    UNIQUE(workspace_id,page_id,external_lead_id),
    UNIQUE(workspace_id,id),
    FOREIGN KEY (workspace_id,id) REFERENCES webhook_item(workspace_id,id),
    FOREIGN KEY (workspace_id,connection_id) REFERENCES integration_connection(workspace_id,id),
    FOREIGN KEY (workspace_id,mapping_version_id) REFERENCES facebook_form_mapping_version(workspace_id,id),
    FOREIGN KEY (workspace_id,contact_id) REFERENCES contact(workspace_id,id),
    FOREIGN KEY (workspace_id,lead_id) REFERENCES lead(workspace_id,id),
    CHECK ((status='COMPLETED')=(lead_id IS NOT NULL AND contact_id IS NOT NULL))
);
CREATE INDEX ix_fb_submission_queue ON facebook_lead_submission(workspace_id,status,received_at DESC,id);
CREATE INDEX ix_fb_submission_form ON facebook_lead_submission(workspace_id,connection_id,external_form_id);
CREATE INDEX ix_fb_submission_date ON facebook_lead_submission(workspace_id,submitted_at DESC);
CREATE INDEX ix_fb_submission_campaign ON facebook_lead_submission(workspace_id,(attribution->>'campaignId'));
CREATE INDEX ix_fb_submission_lead ON facebook_lead_submission(workspace_id,lead_id);
CREATE INDEX ix_fb_submission_raw_retention ON facebook_lead_submission(retrieved_at) WHERE raw_ciphertext IS NOT NULL;
CREATE INDEX ix_fb_history ON audit_event(workspace_id,entity_id,occurred_at) WHERE entity_type='facebook_submission';
