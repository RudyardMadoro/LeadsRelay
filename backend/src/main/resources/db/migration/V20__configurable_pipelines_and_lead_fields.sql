-- Keep lead.status as the stable outcome / reporting category for older clients.
CREATE TABLE sales_pipeline (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES workspace(id),
    name VARCHAR(160) NOT NULL CHECK (btrim(name)<>''),
    archived BOOLEAN NOT NULL DEFAULT false,
    reopen_policy TEXT NOT NULL DEFAULT 'INHERIT'
        CHECK (reopen_policy IN ('INHERIT','KEEP_CLOSED','REVIEW','REOPEN')),
    lost_reasons TEXT[] NOT NULL DEFAULT '{}',
    version BIGINT NOT NULL DEFAULT 1,
    UNIQUE(workspace_id,id)
);
CREATE UNIQUE INDEX uq_active_pipeline_name ON sales_pipeline(workspace_id,lower(name)) WHERE NOT archived;

CREATE TABLE pipeline_stage (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL,
    pipeline_id UUID NOT NULL,
    name VARCHAR(160) NOT NULL CHECK (btrim(name)<>''),
    colour TEXT NOT NULL CHECK (colour ~ '^#[0-9a-fA-F]{6}$'),
    category lead_status NOT NULL,
    display_order INTEGER NOT NULL CHECK(display_order>=0),
    archived BOOLEAN NOT NULL DEFAULT false,
    qualification_required BOOLEAN NOT NULL DEFAULT false,
    required_field_ids UUID[] NOT NULL DEFAULT '{}',
    allowed_transitions UUID[] NOT NULL DEFAULT '{}',
    FOREIGN KEY(workspace_id,pipeline_id) REFERENCES sales_pipeline(workspace_id,id),
    UNIQUE(workspace_id,id),
    UNIQUE(workspace_id,pipeline_id,id),
    UNIQUE(workspace_id,pipeline_id,id,category)
);
CREATE INDEX ix_stage_order ON pipeline_stage(workspace_id,pipeline_id,display_order);
CREATE UNIQUE INDEX uq_entry_and_terminal ON pipeline_stage(workspace_id,pipeline_id,category)
    WHERE NOT archived AND category IN ('NEW','WON','LOST');

ALTER TABLE workspace ADD COLUMN default_pipeline_id UUID,
    ADD FOREIGN KEY(id,default_pipeline_id) REFERENCES sales_pipeline(workspace_id,id);
ALTER TABLE workspace_service ADD COLUMN default_pipeline_id UUID,
    ADD FOREIGN KEY(workspace_id,default_pipeline_id) REFERENCES sales_pipeline(workspace_id,id);
ALTER TABLE lead ADD COLUMN pipeline_id UUID, ADD COLUMN stage_id UUID, ADD COLUMN last_open_stage_id UUID,
    ADD COLUMN field_review_required BOOLEAN NOT NULL DEFAULT false,
    ADD FOREIGN KEY(workspace_id,pipeline_id,stage_id,status) REFERENCES pipeline_stage(workspace_id,pipeline_id,id,category),
    ADD FOREIGN KEY(workspace_id,pipeline_id,last_open_stage_id) REFERENCES pipeline_stage(workspace_id,pipeline_id,id);
CREATE INDEX ix_lead_pipeline_stage ON lead(workspace_id,pipeline_id,stage_id,updated_at DESC);

CREATE FUNCTION seed_sales_pipeline(wid UUID) RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    pid UUID := gen_random_uuid();
    entry_id UUID := gen_random_uuid();
    contacted_id UUID := gen_random_uuid();
    qualified_id UUID := gen_random_uuid();
    proposal_id UUID := gen_random_uuid();
    won_id UUID := gen_random_uuid();
    lost_id UUID := gen_random_uuid();
BEGIN
    INSERT INTO sales_pipeline(id,workspace_id,name) VALUES(pid,wid,'Sales');
    INSERT INTO pipeline_stage(id,workspace_id,pipeline_id,name,colour,category,display_order,qualification_required,allowed_transitions) VALUES
      (entry_id,wid,pid,'New','#1677ff','NEW',0,false,ARRAY[contacted_id,won_id,lost_id]),
      (contacted_id,wid,pid,'Contacted','#08979c','CONTACTED',1,false,ARRAY[entry_id,qualified_id,won_id,lost_id]),
      (qualified_id,wid,pid,'Qualified','#722ed1','QUALIFIED',2,true,ARRAY[contacted_id,proposal_id,won_id,lost_id]),
      (proposal_id,wid,pid,'Proposal sent','#d46b08','PROPOSAL_SENT',3,true,ARRAY[qualified_id,won_id,lost_id]),
      (won_id,wid,pid,'Won','#389e0d','WON',4,true,'{}'),
      (lost_id,wid,pid,'Lost','#cf1322','LOST',5,false,'{}');
    UPDATE workspace SET default_pipeline_id=pid WHERE id=wid;
END $$;
SELECT seed_sales_pipeline(id) FROM workspace;
CREATE FUNCTION initialize_workspace_pipeline() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM seed_sales_pipeline(NEW.id);
    RETURN NEW;
END $$;
CREATE TRIGGER initialize_pipeline AFTER INSERT ON workspace
    FOR EACH ROW EXECUTE FUNCTION initialize_workspace_pipeline();

UPDATE lead l SET pipeline_id=w.default_pipeline_id,stage_id=s.id,
    last_open_stage_id=(SELECT x.id FROM pipeline_stage x
        WHERE x.workspace_id=l.workspace_id AND x.pipeline_id=w.default_pipeline_id AND x.category=l.last_open_status)
FROM workspace w JOIN pipeline_stage s ON s.workspace_id=w.id AND s.pipeline_id=w.default_pipeline_id
WHERE w.id=l.workspace_id AND s.category=l.status;
ALTER TABLE lead ALTER COLUMN pipeline_id SET NOT NULL, ALTER COLUMN stage_id SET NOT NULL;

-- Legacy intake paths, fixtures and seeds all enter a real, workspace-local stage.
CREATE FUNCTION initialize_lead_stage() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.pipeline_id IS NULL THEN
        SELECT coalesce(s.default_pipeline_id,w.default_pipeline_id) INTO NEW.pipeline_id
        FROM workspace_service s JOIN workspace w ON w.id=s.workspace_id
        WHERE s.workspace_id=NEW.workspace_id AND s.id=NEW.service_id;
    END IF;
    IF NEW.stage_id IS NULL THEN
        SELECT s.id INTO NEW.stage_id FROM pipeline_stage s JOIN sales_pipeline p
            ON p.workspace_id=s.workspace_id AND p.id=s.pipeline_id
        WHERE s.workspace_id=NEW.workspace_id AND s.pipeline_id=NEW.pipeline_id
            AND s.category=NEW.status AND NOT s.archived AND NOT p.archived
        ORDER BY s.display_order LIMIT 1 FOR SHARE OF p,s;
    END IF;
    IF NEW.last_open_status IS NOT NULL AND NEW.last_open_stage_id IS NULL THEN
        SELECT s.id INTO NEW.last_open_stage_id FROM pipeline_stage s
        WHERE s.workspace_id=NEW.workspace_id AND s.pipeline_id=NEW.pipeline_id
            AND s.category=NEW.last_open_status AND NOT s.archived ORDER BY s.display_order LIMIT 1;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER initialize_stage BEFORE INSERT ON lead
    FOR EACH ROW EXECUTE FUNCTION initialize_lead_stage();

-- Snapshot the original label and IDs even for records captured by older providers.
CREATE FUNCTION snapshot_initial_stage() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    SELECT NEW.details || jsonb_build_object('stageId',l.stage_id,'stageName',s.name,
        'pipelineId',l.pipeline_id,'pipelineName',p.name) INTO NEW.details
    FROM lead l JOIN pipeline_stage s ON s.workspace_id=l.workspace_id AND s.id=l.stage_id
    JOIN sales_pipeline p ON p.workspace_id=l.workspace_id AND p.id=l.pipeline_id
    WHERE l.workspace_id=NEW.workspace_id AND l.id=NEW.lead_id;
    RETURN NEW;
END $$;
CREATE TRIGGER snapshot_lead_entry BEFORE INSERT ON lead_activity FOR EACH ROW
    WHEN (NEW.event_type IN ('LEAD_CREATED','FACEBOOK_FORM_SUBMITTED')) EXECUTE FUNCTION snapshot_initial_stage();

-- V12 values and form mappings continue using their original field IDs.
ALTER TABLE workspace_custom_field
    ADD COLUMN field_key VARCHAR(80) NOT NULL DEFAULT ('field_' || replace(gen_random_uuid()::text,'-','')),
    ADD COLUMN description VARCHAR(1000) NOT NULL DEFAULT '',
    ADD COLUMN default_value JSONB,
    ADD COLUMN required BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN display_order INTEGER NOT NULL DEFAULT 0 CHECK (display_order>=0),
    ADD COLUMN service_ids UUID[] NOT NULL DEFAULT '{}',
    ADD COLUMN stage_ids UUID[] NOT NULL DEFAULT '{}',
    ADD COLUMN min_value NUMERIC,
    ADD COLUMN max_value NUMERIC,
    ADD COLUMN max_length INTEGER CHECK(max_length BETWEEN 1 AND 10000),
    ADD COLUMN version BIGINT NOT NULL DEFAULT 1,
    ADD CHECK(min_value<=max_value);
CREATE UNIQUE INDEX uq_custom_field_key ON workspace_custom_field(workspace_id,lower(field_key));
CREATE INDEX ix_custom_field_usage ON lead_custom_field_value(workspace_id,field_id,lead_id);
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'LEAD_FIELDS_UPDATED';
