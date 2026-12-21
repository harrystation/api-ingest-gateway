-- Metadata schema for ai-ingest-gateway.
-- Kept MySQL-compatible; local development runs H2 in MySQL mode.

CREATE TABLE sys_user (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(64) NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE data_source (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(128) NOT NULL UNIQUE,
    db_type VARCHAR(32) NOT NULL,
    host VARCHAR(255),
    port INT,
    db_name VARCHAR(128),
    jdbc_url VARCHAR(1000),
    username VARCHAR(128),
    password_cipher VARCHAR(1000) NOT NULL DEFAULT '',
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE api_key (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    data_source_id BIGINT NOT NULL,
    key_hash CHAR(64) NOT NULL UNIQUE,
    key_prefix VARCHAR(16) NOT NULL,
    allowed_tables TEXT,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_api_key_data_source FOREIGN KEY (data_source_id) REFERENCES data_source(id) ON DELETE CASCADE
);

CREATE TABLE ingest_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    api_key_id BIGINT,
    data_source_id BIGINT,
    table_name VARCHAR(255),
    request_id VARCHAR(128),
    row_count INT,
    affected_rows INT,
    status VARCHAR(16) NOT NULL,
    error_message VARCHAR(1000),
    duration_ms BIGINT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_ingest_log_created_at ON ingest_log(created_at);
CREATE INDEX idx_ingest_log_request_id ON ingest_log(request_id);
