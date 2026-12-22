CREATE INDEX idx_call_log_status_created ON data_call_log(status, created_at);
CREATE INDEX idx_call_log_operation_created ON data_call_log(operation, created_at);
CREATE INDEX idx_ingest_log_status_created ON ingest_log(status, created_at);
CREATE INDEX idx_audit_actor_created ON admin_audit_log(actor_username, created_at);
CREATE INDEX idx_audit_result_created ON admin_audit_log(result, created_at);
CREATE INDEX idx_cleanup_run_started_at ON cleanup_run(started_at);
