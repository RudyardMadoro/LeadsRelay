CREATE TYPE lead_intake_source AS ENUM ('MANUAL', 'META');
CREATE TYPE lead_status AS ENUM ('NEW');

CREATE TABLE workspace_service (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES workspace(id),
    name VARCHAR(200) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (workspace_id, id)
);
CREATE UNIQUE INDEX uq_active_workspace_service_name ON workspace_service(workspace_id, lower(name)) WHERE active;

CREATE TABLE contact (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES workspace(id),
    display_name VARCHAR(200) NOT NULL,
    company_name VARCHAR(200),
    email VARCHAR(320),
    normalized_email VARCHAR(320),
    phone VARCHAR(100),
    normalized_phone VARCHAR(32),
    created_by UUID NOT NULL REFERENCES app_user(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (workspace_id, id),
    CONSTRAINT contact_method_present CHECK (email IS NOT NULL OR phone IS NOT NULL)
);
CREATE INDEX ix_contact_email_match ON contact(workspace_id, normalized_email) WHERE normalized_email IS NOT NULL;
CREATE INDEX ix_contact_phone_match ON contact(workspace_id, normalized_phone) WHERE normalized_phone IS NOT NULL;

CREATE TABLE lead (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES workspace(id),
    contact_id UUID NOT NULL,
    service_id UUID NOT NULL,
    title VARCHAR(300) NOT NULL,
    enquiry_summary TEXT,
    status lead_status NOT NULL DEFAULT 'NEW',
    intake_source lead_intake_source NOT NULL,
    marketing_channel VARCHAR(100),
    campaign VARCHAR(200),
    created_by UUID NOT NULL REFERENCES app_user(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (workspace_id, id),
    FOREIGN KEY (workspace_id, contact_id) REFERENCES contact(workspace_id, id),
    FOREIGN KEY (workspace_id, service_id) REFERENCES workspace_service(workspace_id, id)
);
CREATE INDEX ix_lead_workspace_created ON lead(workspace_id, created_at DESC, id DESC);
CREATE INDEX ix_lead_filters ON lead(workspace_id, service_id, intake_source, status);

CREATE TABLE lead_request (
    workspace_id UUID NOT NULL REFERENCES workspace(id),
    request_key VARCHAR(200) NOT NULL,
    lead_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (workspace_id, request_key),
    FOREIGN KEY (workspace_id, lead_id) REFERENCES lead(workspace_id, id)
);

COMMENT ON COLUMN lead.intake_source IS 'How the record entered LeadsRelay; manual intake is assigned by the server.';
COMMENT ON COLUMN lead.marketing_channel IS 'Optional marketing attribution, independent from intake source.';
