INSERT INTO system_config (config_key, config_value, value_type, group_name, description, restart_required) VALUES
    ('cleanup.schedule', '0 30 2 * * *', 'STRING', '日志', '日志清理调度（Spring cron，UTC，重启生效）', TRUE);
