ALTER TABLE pn_care_incident ADD COLUMN alert_event_id BIGINT NULL;
ALTER TABLE pn_care_incident ADD CONSTRAINT fk_pn_care_incident_alert
    FOREIGN KEY (alert_event_id) REFERENCES pn_alert_event(id);
CREATE INDEX idx_pn_care_incident_alert_order ON pn_care_incident(alert_event_id, order_id);
