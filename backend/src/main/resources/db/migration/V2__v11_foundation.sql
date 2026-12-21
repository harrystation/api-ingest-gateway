-- V1.1 schema foundation.
-- H2 (MODE=MySQL) for local development and MySQL 8 for production.

-- ------------------------------------------------------------
-- Users / refresh tokens
-- ------------------------------------------------------------
ALTER TABLE sys_user ADD COLUMN role VARCHAR(16) NOT NULL DEFAULT 'ADMIN';
ALTER TABLE sys_user ADD COLUMN token_version INT NOT NULL DEFAULT 0;
ALTER TABLE sys_user ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE sys_user ADD COLUMN updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP;

CREATE TABLE user_refresh_token (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    token_hash CHAR(64) NOT NULL UNIQUE,
    family_id VARCHAR(64) NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    consumed_at TIMESTAMP NULL,
    revoked_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_refresh_token_user FOREIGN KEY (user_id) REFERENCES sys_user(id) ON DELETE CASCADE
);
CREATE INDEX idx_refresh_token_user ON user_refresh_token(user_id);
CREATE INDEX idx_refresh_token_family ON user_refresh_token(family_id);

-- ------------------------------------------------------------
-- JDBC driver artifacts
-- ------------------------------------------------------------
CREATE TABLE plugin_file (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    kind VARCHAR(32) NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    stored_path VARCHAR(1000) NOT NULL,
    size_bytes BIGINT NOT NULL,
    sha256 CHAR(64) NOT NULL,
    uploaded_by BIGINT,
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_plugin_file_sha256 ON plugin_file(sha256);

CREATE TABLE jdbc_driver (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(64) NOT NULL UNIQUE,
    name VARCHAR(128) NOT NULL,
    driver_class VARCHAR(255) NOT NULL,
    jar_file_id BIGINT,
    version_label VARCHAR(64),
    builtin BOOLEAN NOT NULL DEFAULT FALSE,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    lifecycle_status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_jdbc_driver_file FOREIGN KEY (jar_file_id) REFERENCES plugin_file(id)
);

INSERT INTO jdbc_driver (code, name, driver_class, version_label, builtin, enabled, lifecycle_status) VALUES
    ('mysql', 'MySQL', 'com.mysql.cj.jdbc.Driver', NULL, TRUE, TRUE, 'ACTIVE'),
    ('starrocks', 'StarRocks', 'com.mysql.cj.jdbc.Driver', NULL, TRUE, TRUE, 'ACTIVE'),
    ('h2', 'H2', 'org.h2.Driver', NULL, TRUE, TRUE, 'ACTIVE');

-- ------------------------------------------------------------
-- Data source extensions
-- ------------------------------------------------------------
ALTER TABLE data_source ADD COLUMN driver_id BIGINT NULL;
ALTER TABLE data_source ADD COLUMN write_policy VARCHAR(32) NOT NULL DEFAULT 'REQUIRE_TRANSACTION';
ALTER TABLE data_source ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE data_source ADD COLUMN pool_max INT NOT NULL DEFAULT 5;
ALTER TABLE data_source ADD COLUMN pool_min INT NOT NULL DEFAULT 0;
ALTER TABLE data_source ADD COLUMN connection_timeout_ms INT NOT NULL DEFAULT 3000;
ALTER TABLE data_source ADD COLUMN max_concurrency INT NOT NULL DEFAULT 5;
ALTER TABLE data_source ADD COLUMN timezone VARCHAR(64) NULL;

UPDATE data_source
SET driver_id = (SELECT d.id FROM jdbc_driver d WHERE d.code = LOWER(data_source.db_type))
WHERE driver_id IS NULL;

UPDATE data_source
SET jdbc_url = CONCAT(
        'jdbc:mysql://', host, ':',
        COALESCE(port, CASE WHEN db_type = 'starrocks' THEN 9030 ELSE 3306 END), '/',
        db_name,
        '?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=10000')
WHERE db_type IN ('mysql', 'starrocks')
  AND (jdbc_url IS NULL OR jdbc_url = '')
  AND host IS NOT NULL
  AND db_name IS NOT NULL;

ALTER TABLE data_source ADD CONSTRAINT fk_data_source_driver
    FOREIGN KEY (driver_id) REFERENCES jdbc_driver(id);

-- ------------------------------------------------------------
-- Optional endpoint templates and machine tokens
-- ------------------------------------------------------------
CREATE TABLE endpoint_template (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(64) NOT NULL UNIQUE,
    name VARCHAR(128) NOT NULL,
    data_source_id BIGINT NOT NULL,
    input_plugin_code VARCHAR(64) NOT NULL DEFAULT 'json',
    allowed_tables_json TEXT NOT NULL,
    allowed_operations_json TEXT NOT NULL,
    default_limits_json TEXT,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_endpoint_template_ds FOREIGN KEY (data_source_id) REFERENCES data_source(id)
);
CREATE INDEX idx_endpoint_template_ds ON endpoint_template(data_source_id);

CREATE TABLE api_token (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    data_source_id BIGINT NOT NULL,
    input_plugin_code VARCHAR(64) NOT NULL DEFAULT 'json',
    token_hash CHAR(64) NOT NULL UNIQUE,
    token_prefix VARCHAR(16) NOT NULL,
    allowed_tables_json TEXT NOT NULL,
    allowed_operations_json TEXT NOT NULL,
    source_endpoint_template_id BIGINT,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    expires_at TIMESTAMP NULL,
    revoked_at TIMESTAMP NULL,
    last_used_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_api_token_ds FOREIGN KEY (data_source_id) REFERENCES data_source(id),
    CONSTRAINT fk_api_token_endpoint FOREIGN KEY (source_endpoint_template_id) REFERENCES endpoint_template(id)
);
CREATE INDEX idx_api_token_ds ON api_token(data_source_id);

INSERT INTO api_token (
    name, data_source_id, input_plugin_code, token_hash, token_prefix,
    allowed_tables_json, allowed_operations_json, enabled, created_at, updated_at)
SELECT
    name,
    data_source_id,
    'json',
    key_hash,
    key_prefix,
    CASE
        WHEN allowed_tables IS NULL OR allowed_tables = '' THEN '[]'
        ELSE CONCAT('["', REPLACE(allowed_tables, ',', '","'), '"]')
    END,
    '["INSERT"]',
    enabled,
    created_at,
    updated_at
FROM api_key;

-- ------------------------------------------------------------
-- System configuration
-- ------------------------------------------------------------
CREATE TABLE system_config (
    config_key VARCHAR(128) PRIMARY KEY,
    config_value VARCHAR(1000) NOT NULL,
    value_type VARCHAR(16) NOT NULL,
    group_name VARCHAR(64),
    description VARCHAR(512),
    restart_required BOOLEAN NOT NULL DEFAULT FALSE,
    version BIGINT NOT NULL DEFAULT 0,
    updated_by VARCHAR(64),
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

INSERT INTO system_config (config_key, config_value, value_type, group_name, description, restart_required) VALUES
    ('auth.registration.enabled', 'false', 'BOOL', '认证', '是否开放注册，默认关闭', FALSE),
    ('auth.access-ttl-minutes', '30', 'INT', '认证', 'JWT access token 有效期（分钟）', FALSE),
    ('auth.refresh-ttl-days', '7', 'INT', '认证', 'refresh token 有效期（天）', FALSE),
    ('auth.login.max-failures', '5', 'INT', '认证', '登录失败锁定阈值', FALSE),
    ('auth.login.lock-minutes', '15', 'INT', '认证', '登录锁定时长（分钟）', FALSE),
    ('data.execution.max-concurrency', '10', 'INT', '并发', '全局数据执行最大并发', FALSE),
    ('data.execution.queue-capacity', '100', 'INT', '并发', '等待队列任务数上限', TRUE),
    ('data.execution.queue-timeout-seconds', '30', 'INT', '并发', '排队等待上限（秒）', FALSE),
    ('data.execution.queue-memory-mb', '64', 'INT', '并发', '等待队列原始请求体总内存上限', TRUE),
    ('data.execution.retry-after-seconds', '1', 'INT', '并发', '429 响应 Retry-After（秒）', FALSE),
    ('data.intake.max-concurrent', '20', 'INT', '并发', '接收请求体并发上限', FALSE),
    ('data.intake.memory-mb', '64', 'INT', '并发', '接收阶段请求体内存上限', TRUE),
    ('data.max-json-bytes', '5242880', 'INT', '数据', '单个 JSON 请求体最大字节数', FALSE),
    ('data.max-insert-rows', '1000', 'INT', '数据', '单次 INSERT 最大行数', FALSE),
    ('data.select.default-limit', '100', 'INT', '数据', 'SELECT 默认返回行数', FALSE),
    ('data.select.max-limit', '1000', 'INT', '数据', 'SELECT 最大返回行数', FALSE),
    ('data.select.max-response-bytes', '5242880', 'INT', '数据', 'SELECT 响应体最大字节数', FALSE),
    ('data.statement-timeout-seconds', '10', 'INT', '数据', '目标语句超时（秒）', FALSE),
    ('data.execution-budget-seconds', '15', 'INT', '数据', '单次执行预算（秒）', FALSE),
    ('data.shutdown-drain-seconds', '30', 'INT', '数据', '停机等待在途任务时间（秒）', FALSE),
    ('server.async-timeout-seconds', '50', 'INT', '并发', '异步 HTTP 超时（秒）', TRUE),
    ('datasource.default-concurrency', '5', 'INT', '数据源', '新数据源默认单源并发', FALSE),
    ('datasource.pool-max', '5', 'INT', '数据源', '新数据源默认 Hikari 最大连接数', FALSE),
    ('datasource.pool-min', '0', 'INT', '数据源', '新数据源默认 Hikari 最小空闲连接数', FALSE),
    ('driver.upload.max-size-mb', '50', 'INT', '插件', 'JDBC 驱动 jar 上传上限（MB）', FALSE),
    ('metadata.cache-ttl-seconds', '60', 'INT', '数据', '目标表元数据缓存时间（秒）', FALSE),
    ('log.call.retention-days', '30', 'INT', '日志', '调用日志保留天数', FALSE),
    ('log.audit.retention-days', '90', 'INT', '日志', '管理审计保留天数', FALSE),
    ('cleanup.batch-size', '1000', 'INT', '日志', '日志清理每批删除行数', FALSE),
    ('storage.jdbc-dir', 'plugins/jdbc', 'STRING', '插件', '上传 JDBC 驱动目录（相对 storage.root）', TRUE);

-- ------------------------------------------------------------
-- Call logs, admin audit, cleanup runs
-- ------------------------------------------------------------
CREATE TABLE data_call_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    trace_id VARCHAR(64),
    request_id VARCHAR(128),
    token_id BIGINT,
    data_source_id BIGINT,
    input_plugin_code VARCHAR(64),
    table_name VARCHAR(255),
    operation VARCHAR(16),
    status VARCHAR(16) NOT NULL,
    input_rows INT,
    returned_rows INT,
    affected_rows INT,
    affected_rows_reliable BOOLEAN,
    transactional BOOLEAN,
    queue_wait_ms BIGINT,
    execution_ms BIGINT,
    duration_ms BIGINT,
    sql_state VARCHAR(64),
    vendor_code INT,
    error_code VARCHAR(64),
    safe_error_message VARCHAR(1000),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_call_log_created_at ON data_call_log(created_at);
CREATE INDEX idx_call_log_token ON data_call_log(token_id, created_at);
CREATE INDEX idx_call_log_data_source ON data_call_log(data_source_id, created_at);
CREATE INDEX idx_call_log_request ON data_call_log(request_id);

CREATE TABLE admin_audit_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    actor_id BIGINT,
    actor_username VARCHAR(64),
    action VARCHAR(128) NOT NULL,
    object_type VARCHAR(64),
    object_id VARCHAR(64),
    result VARCHAR(16),
    summary VARCHAR(1000),
    source_ip VARCHAR(64),
    trace_id VARCHAR(64),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_audit_log_created_at ON admin_audit_log(created_at);

CREATE TABLE cleanup_run (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_code VARCHAR(64) NOT NULL,
    started_at TIMESTAMP NOT NULL,
    finished_at TIMESTAMP NULL,
    deleted_rows BIGINT,
    status VARCHAR(16) NOT NULL,
    safe_error_message VARCHAR(1000)
);
