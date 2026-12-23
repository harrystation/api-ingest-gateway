-- V1.2 Step 3: token ownership, current grant link and independent table-info.

ALTER TABLE api_token
    ADD COLUMN owner_type VARCHAR(16) NOT NULL DEFAULT 'ADMIN';
ALTER TABLE api_token
    ADD COLUMN owner_user_id BIGINT NULL;
ALTER TABLE api_token
    ADD COLUMN grant_id BIGINT NULL;
ALTER TABLE api_token
    ADD COLUMN grant_version BIGINT NULL;
ALTER TABLE api_token
    ADD COLUMN allow_table_info BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE api_token
    ADD CONSTRAINT chk_api_token_owner_type
    CHECK (owner_type IN ('ADMIN', 'USER'));

ALTER TABLE api_token
    ADD CONSTRAINT chk_api_token_owner_shape
    CHECK (
        (owner_type = 'ADMIN'
            AND owner_user_id IS NULL AND grant_id IS NULL AND grant_version IS NULL)
        OR
        (owner_type = 'USER'
            AND owner_user_id IS NOT NULL AND grant_id IS NOT NULL AND grant_version IS NOT NULL)
    );

ALTER TABLE api_token
    ADD CONSTRAINT fk_api_token_owner_user
    FOREIGN KEY (owner_user_id) REFERENCES sys_user(id);

ALTER TABLE api_token
    ADD CONSTRAINT fk_api_token_grant
    FOREIGN KEY (grant_id) REFERENCES data_source_grant(id);

ALTER TABLE api_token
    ADD CONSTRAINT fk_api_token_grant_identity
    FOREIGN KEY (grant_id, owner_user_id, data_source_id)
    REFERENCES data_source_grant(id, user_id, data_source_id);

ALTER TABLE api_token
    ADD CONSTRAINT chk_api_token_capability
    CHECK (allow_table_info = TRUE OR allowed_operations_json <> '[]');

CREATE INDEX idx_api_token_owner_user
    ON api_token(owner_user_id, id);
CREATE INDEX idx_api_token_grant_revoked
    ON api_token(grant_id, revoked_at);
