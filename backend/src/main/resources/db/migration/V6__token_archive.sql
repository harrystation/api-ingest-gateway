CREATE TABLE api_token_archive (
 token_id BIGINT PRIMARY KEY,
 archived_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 CONSTRAINT fk_token_archive_token FOREIGN KEY (token_id) REFERENCES api_token(id)
);
