CREATE TABLE application_metadata (
    metadata_key VARCHAR(100) PRIMARY KEY,
    metadata_value VARCHAR(500) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

INSERT INTO application_metadata (metadata_key, metadata_value)
VALUES ('schema_foundation', 'LeadsRelay Phase 1');

COMMENT ON TABLE application_metadata IS
    'Foundation-only application metadata. Domain tables are intentionally deferred.';

