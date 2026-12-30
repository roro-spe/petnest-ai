-- P7：设备、绑定、统一遥测、告警规则与告警事件。
-- 设备/绑定保留历史；遥测按 source 明确区分模拟与真实；告警每个规则设备最多一个 OPEN 记录。
CREATE TABLE pn_device (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    external_id VARCHAR(128) NOT NULL,
    name VARCHAR(64) NOT NULL,
    source VARCHAR(16) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (source, external_id),
    CHECK (source IN ('SIMULATED','HUAWEI_IOT')),
    FOREIGN KEY (created_by) REFERENCES pn_account(id)
);
CREATE TABLE pn_device_binding (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    device_id BIGINT NOT NULL,
    target_type VARCHAR(8) NOT NULL,
    target_id BIGINT NOT NULL,
    valid_from TIMESTAMP NOT NULL,
    valid_to TIMESTAMP NULL,
    note VARCHAR(200),
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (target_type IN ('ROOM','SLOT')),
    CHECK (valid_to IS NULL OR valid_to > valid_from),
    FOREIGN KEY (device_id) REFERENCES pn_device(id),
    FOREIGN KEY (created_by) REFERENCES pn_account(id)
);
CREATE INDEX idx_pn_device_binding_device ON pn_device_binding(device_id, valid_from);
CREATE INDEX idx_pn_device_binding_target ON pn_device_binding(target_type, target_id, valid_from);
CREATE TABLE pn_telemetry (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    device_id BIGINT NOT NULL,
    event_id VARCHAR(128) NOT NULL,
    metric VARCHAR(32) NOT NULL,
    sample_at TIMESTAMP NOT NULL,
    received_at TIMESTAMP NOT NULL,
    reading_value DECIMAL(10,2) NOT NULL,
    unit VARCHAR(8) NOT NULL,
    source VARCHAR(16) NOT NULL,
    UNIQUE (device_id, event_id, metric),
    CHECK (source IN ('SIMULATED','HUAWEI_IOT')),
    FOREIGN KEY (device_id) REFERENCES pn_device(id)
);
CREATE INDEX idx_pn_telemetry_device_metric_sample ON pn_telemetry(device_id, metric, sample_at, id);
CREATE INDEX idx_pn_telemetry_device_received ON pn_telemetry(device_id, received_at);
CREATE TABLE pn_alert_rule (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(32) NOT NULL UNIQUE,
    name VARCHAR(64) NOT NULL,
    metric VARCHAR(32) NOT NULL,
    threshold DECIMAL(10,2) NOT NULL,
    consecutive_count INT NOT NULL,
    cooldown_seconds INT NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (consecutive_count BETWEEN 1 AND 20),
    CHECK (cooldown_seconds BETWEEN 0 AND 86400),
    FOREIGN KEY (created_by) REFERENCES pn_account(id)
);
CREATE TABLE pn_alert_event (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    rule_id BIGINT NOT NULL,
    device_id BIGINT NOT NULL,
    metric VARCHAR(32) NOT NULL,
    source VARCHAR(16) NOT NULL,
    threshold DECIMAL(10,2) NOT NULL,
    opened_value DECIMAL(10,2) NOT NULL,
    state VARCHAR(12) NOT NULL,
    open_marker VARCHAR(100) NULL,
    opened_at TIMESTAMP NOT NULL,
    closed_at TIMESTAMP NULL,
    close_reason VARCHAR(24) NULL,
    acknowledged_by BIGINT NULL,
    acknowledged_at TIMESTAMP NULL,
    ack_note VARCHAR(500) NULL,
    version BIGINT NOT NULL DEFAULT 0,
    UNIQUE (open_marker),
    CHECK (state IN ('OPEN','CLOSED')),
    CHECK (source IN ('SIMULATED','HUAWEI_IOT')),
    FOREIGN KEY (rule_id) REFERENCES pn_alert_rule(id),
    FOREIGN KEY (device_id) REFERENCES pn_device(id),
    FOREIGN KEY (acknowledged_by) REFERENCES pn_account(id)
);
CREATE INDEX idx_pn_alert_event_state ON pn_alert_event(state, opened_at);
CREATE INDEX idx_pn_alert_event_device ON pn_alert_event(device_id, rule_id, state);
CREATE TABLE pn_device_sim_state (
    device_id BIGINT NOT NULL PRIMARY KEY,
    scenario VARCHAR(24) NOT NULL DEFAULT 'normal',
    updated_by BIGINT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (device_id) REFERENCES pn_device(id),
    FOREIGN KEY (updated_by) REFERENCES pn_account(id)
);
