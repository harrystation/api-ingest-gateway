-- V1.2 Step 2: data source capabilities and user data source grants.
-- Existing data sources keep all four CRUD operations and do not gain table-info.

ALTER TABLE data_source
    ADD COLUMN allowed_operations_json VARCHAR(255) NOT NULL
        DEFAULT '["INSERT","SELECT","UPDATE","DELETE"]';
ALTER TABLE data_source
    ADD COLUMN allow_table_info BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE data_source
    ADD CONSTRAINT chk_data_source_capability
    CHECK (allow_table_info = TRUE OR allowed_operations_json <> '[]');

CREATE TABLE data_source_grant (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    data_source_id BIGINT NOT NULL,
    allowed_tables_json TEXT NOT NULL,
    allowed_operations_json VARCHAR(255) NOT NULL,
    allow_table_info BOOLEAN NOT NULL DEFAULT FALSE,
    version BIGINT NOT NULL DEFAULT 0,
    revoked_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_data_source_grant_user FOREIGN KEY (user_id) REFERENCES sys_user(id),
    CONSTRAINT fk_data_source_grant_ds FOREIGN KEY (data_source_id) REFERENCES data_source(id),
    CONSTRAINT chk_data_source_grant_capability
        CHECK (allow_table_info = TRUE OR allowed_operations_json <> '[]'),
    CONSTRAINT uq_data_source_grant_identity UNIQUE (id, user_id, data_source_id)
);

CREATE INDEX idx_data_source_grant_user_revoked
    ON data_source_grant(user_id, revoked_at);
CREATE INDEX idx_data_source_grant_ds_revoked
    ON data_source_grant(data_source_id, revoked_at);

CREATE TABLE data_source_grant_current (
    user_id BIGINT NOT NULL,
    data_source_id BIGINT NOT NULL,
    grant_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, data_source_id),
    CONSTRAINT uq_data_source_grant_current_grant UNIQUE (grant_id),
    CONSTRAINT fk_data_source_grant_current_grant
        FOREIGN KEY (grant_id) REFERENCES data_source_grant(id),
    CONSTRAINT fk_data_source_grant_current_identity
        FOREIGN KEY (grant_id, user_id, data_source_id)
        REFERENCES data_source_grant(id, user_id, data_source_id)
);
