CREATE TABLE pn_notification_delivery (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    notification_id BIGINT NOT NULL,
    channel VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP NULL,
    last_error VARCHAR(300),
    sent_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    UNIQUE (notification_id, channel),
    CHECK (channel IN ('IN_APP','SSE','WEIXIN')),
    CHECK (status IN ('PENDING','SENT','FAILED','SKIPPED','DEAD')),
    FOREIGN KEY (notification_id) REFERENCES pn_notification(id)
);
CREATE INDEX idx_pn_notification_delivery_retry ON pn_notification_delivery(status, next_attempt_at);

CREATE TABLE pn_notification_delivery_attempt (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    delivery_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    status VARCHAR(16) NOT NULL,
    error VARCHAR(300),
    attempted_at TIMESTAMP NOT NULL,
    CHECK (status IN ('SENT','FAILED','SKIPPED')),
    FOREIGN KEY (delivery_id) REFERENCES pn_notification_delivery(id)
);
CREATE INDEX idx_pn_notification_delivery_attempt_delivery ON pn_notification_delivery_attempt(delivery_id, attempt_no);
