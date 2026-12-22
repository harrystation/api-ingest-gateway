CREATE TABLE admin_settings_state (
    id INT PRIMARY KEY,
    version BIGINT NOT NULL
);

INSERT INTO admin_settings_state (id, version) VALUES (1, 0);
