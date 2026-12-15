CREATE TABLE workspace_custom_field (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES workspace(id),
    label VARCHAR(160) NOT NULL CHECK (length(trim(label)) > 0),
    field_type TEXT NOT NULL CHECK (field_type IN ('SHORT_TEXT','LONG_TEXT','NUMBER','DECIMAL','CURRENCY',
        'DATE','BOOLEAN','SINGLE_SELECT','MULTI_SELECT','EMAIL','PHONE')),
    options JSONB NOT NULL DEFAULT '[]' CHECK (jsonb_typeof(options) = 'array'),
    archived BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (workspace_id, id)
);
CREATE UNIQUE INDEX uq_workspace_custom_field_label ON workspace_custom_field(workspace_id, lower(label)) WHERE NOT archived;

CREATE TABLE lead_custom_field_value (
    workspace_id UUID NOT NULL,
    lead_id UUID NOT NULL,
    field_id UUID NOT NULL,
    value JSONB NOT NULL CHECK (value <> 'null'::jsonb),
    PRIMARY KEY (workspace_id, lead_id, field_id),
    FOREIGN KEY (workspace_id, lead_id) REFERENCES lead(workspace_id, id) ON DELETE CASCADE,
    FOREIGN KEY (workspace_id, field_id) REFERENCES workspace_custom_field(workspace_id, id)
);
ALTER TABLE lead ADD COLUMN estimated_budget NUMERIC(19,4);
ALTER TABLE contact
    ADD COLUMN first_name VARCHAR(200),
    ADD COLUMN last_name VARCHAR(200),
    ADD COLUMN job_title VARCHAR(200),
    ADD COLUMN city VARCHAR(200),
    ADD COLUMN state_region VARCHAR(200),
    ADD COLUMN country VARCHAR(200),
    ADD COLUMN postal_code VARCHAR(40);

CREATE TABLE facebook_form_mapping_version (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL,
    form_id UUID NOT NULL,
    revision INTEGER NOT NULL CHECK (revision > 0),
    configuration JSONB NOT NULL CHECK (jsonb_typeof(configuration) = 'object'),
    question_snapshot JSONB NOT NULL CHECK (jsonb_typeof(question_snapshot) = 'array'),
    activated BOOLEAN NOT NULL,
    created_by UUID NOT NULL REFERENCES app_user(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (workspace_id, form_id) REFERENCES facebook_instant_form(workspace_id, id),
    UNIQUE (workspace_id, id),
    UNIQUE (workspace_id, form_id, revision),
    UNIQUE (workspace_id, form_id, id)
);
ALTER TABLE facebook_instant_form
    ADD COLUMN active_mapping_id UUID,
    ADD FOREIGN KEY (workspace_id, id, active_mapping_id) REFERENCES facebook_form_mapping_version(workspace_id,form_id,id);
