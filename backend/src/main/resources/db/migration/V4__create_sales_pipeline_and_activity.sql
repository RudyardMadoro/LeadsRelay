ALTER TABLE lead ALTER COLUMN status DROP DEFAULT;
ALTER TABLE lead ALTER COLUMN status TYPE VARCHAR(30) USING status::text;
DROP TYPE lead_status;
CREATE TYPE lead_status AS ENUM ('NEW','CONTACTED','QUALIFIED','PROPOSAL_SENT','WON','LOST');
ALTER TABLE lead ALTER COLUMN status TYPE lead_status USING status::lead_status;
ALTER TABLE lead ALTER COLUMN status SET DEFAULT 'NEW';

ALTER TABLE lead
    ADD COLUMN qualification_summary TEXT,
    ADD COLUMN outcome VARCHAR(10),
    ADD COLUMN loss_reason TEXT,
    ADD COLUMN closed_at TIMESTAMPTZ,
    ADD COLUMN closed_by UUID REFERENCES app_user(id),
    ADD COLUMN last_open_status lead_status,
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0,
    ADD CONSTRAINT lead_closure_consistent CHECK (
        (status IN ('WON','LOST') AND outcome = status::text AND closed_at IS NOT NULL AND closed_by IS NOT NULL)
        OR (status NOT IN ('WON','LOST') AND outcome IS NULL AND loss_reason IS NULL AND closed_at IS NULL AND closed_by IS NULL)
    ),
    ADD CONSTRAINT lost_reason_present CHECK (status <> 'LOST' OR btrim(loss_reason) <> '');

CREATE TYPE lead_activity_type AS ENUM ('LEAD_CREATED','STAGE_CHANGED','LEAD_WON','LEAD_LOST','LEAD_REOPENED');
CREATE TABLE lead_activity (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES workspace(id),
    lead_id UUID NOT NULL,
    event_type lead_activity_type NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    actor_user_id UUID REFERENCES app_user(id) ON DELETE SET NULL,
    actor_label VARCHAR(200) NOT NULL,
    details JSONB NOT NULL DEFAULT '{}'::jsonb,
    FOREIGN KEY (workspace_id, lead_id) REFERENCES lead(workspace_id, id)
);
CREATE INDEX ix_lead_activity_timeline ON lead_activity(workspace_id, lead_id, occurred_at DESC, id DESC);
CREATE INDEX ix_lead_pipeline ON lead(workspace_id, status, service_id, intake_source);

COMMENT ON COLUMN lead.version IS 'Optimistic concurrency token incremented by every accepted workflow command.';
COMMENT ON TABLE lead_activity IS 'Sales timeline events; intentionally separate from administrative audit_event.';
