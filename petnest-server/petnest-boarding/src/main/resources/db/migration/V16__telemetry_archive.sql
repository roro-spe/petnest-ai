CREATE TABLE pn_telemetry_archive (
    id BIGINT NOT NULL PRIMARY KEY,
    device_id BIGINT NOT NULL,
    event_id VARCHAR(128) NOT NULL,
    metric VARCHAR(32) NOT NULL,
    sample_at TIMESTAMP NOT NULL,
    received_at TIMESTAMP NOT NULL,
    reading_value DECIMAL(10,2) NOT NULL,
    unit VARCHAR(8) NOT NULL,
    source VARCHAR(16) NOT NULL,
    archived_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_pn_telemetry_archive_device ON pn_telemetry_archive(device_id, metric, sample_at);
