CREATE TABLE pn_order (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_no VARCHAR(64) NOT NULL UNIQUE,
    owner_id BIGINT NOT NULL,
    pet_id BIGINT NOT NULL,
    slot_id BIGINT NOT NULL,
    arrival DATE NOT NULL,
    departure DATE NOT NULL,
    status VARCHAR(24) NOT NULL,
    creator_id BIGINT NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    cancelled_at TIMESTAMP NULL,
    cancel_reason VARCHAR(500),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (owner_id) REFERENCES pn_owner(id),
    FOREIGN KEY (pet_id) REFERENCES pn_pet(id),
    FOREIGN KEY (slot_id) REFERENCES pn_slot(id),
    FOREIGN KEY (creator_id) REFERENCES pn_account(id),
    CHECK (departure > arrival)
);
CREATE INDEX idx_pn_order_owner ON pn_order(owner_id, id);
CREATE TABLE pn_occupancy_night (
    order_id BIGINT NOT NULL,
    slot_id BIGINT NOT NULL,
    pet_id BIGINT NOT NULL,
    night DATE NOT NULL,
    PRIMARY KEY (order_id, night),
    UNIQUE (slot_id, night),
    UNIQUE (pet_id, night),
    FOREIGN KEY (order_id) REFERENCES pn_order(id),
    FOREIGN KEY (slot_id) REFERENCES pn_slot(id),
    FOREIGN KEY (pet_id) REFERENCES pn_pet(id)
);
CREATE TABLE pn_order_request (
    actor_id BIGINT NOT NULL,
    operation VARCHAR(24) NOT NULL,
    request_key VARCHAR(128) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    order_id BIGINT NOT NULL,
    PRIMARY KEY (actor_id, operation, request_key),
    FOREIGN KEY (actor_id) REFERENCES pn_account(id),
    FOREIGN KEY (order_id) REFERENCES pn_order(id)
);
CREATE TABLE pn_order_event (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL,
    action VARCHAR(24) NOT NULL,
    actor_id BIGINT NOT NULL,
    reason VARCHAR(500),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (order_id) REFERENCES pn_order(id),
    FOREIGN KEY (actor_id) REFERENCES pn_account(id)
);
