ALTER TABLE pn_room_type ADD COLUMN base_price_cents BIGINT;

CREATE TABLE pn_price_rule (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    room_type_id BIGINT NOT NULL,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    price_cents BIGINT NOT NULL,
    priority INT NOT NULL DEFAULT 0,
    note VARCHAR(200),
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (end_date >= start_date),
    CHECK (price_cents > 0),
    FOREIGN KEY (room_type_id) REFERENCES pn_room_type(id),
    FOREIGN KEY (created_by) REFERENCES pn_account(id)
);
CREATE INDEX idx_pn_price_rule_room_range ON pn_price_rule(room_type_id, start_date, end_date);

ALTER TABLE pn_order ADD COLUMN total_cents BIGINT NOT NULL DEFAULT 0;

CREATE TABLE pn_order_price_night (
    order_id BIGINT NOT NULL,
    night DATE NOT NULL,
    room_type_id BIGINT NOT NULL,
    base_price_cents BIGINT,
    price_rule_id BIGINT,
    rule_note VARCHAR(200),
    price_cents BIGINT NOT NULL,
    PRIMARY KEY (order_id, night),
    CHECK (price_cents > 0),
    FOREIGN KEY (order_id) REFERENCES pn_order(id)
);

CREATE TABLE pn_order_payment (
    order_id BIGINT NOT NULL PRIMARY KEY,
    status VARCHAR(24) NOT NULL DEFAULT 'UNPAID',
    paid_cents BIGINT NOT NULL DEFAULT 0,
    refunded_cents BIGINT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (order_id) REFERENCES pn_order(id)
);

CREATE TABLE pn_payment_transaction (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL,
    txn_type VARCHAR(16) NOT NULL,
    amount_cents BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    provider VARCHAR(16) NOT NULL DEFAULT 'MOCK',
    actor_id BIGINT NOT NULL,
    request_key VARCHAR(128) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    reason VARCHAR(500),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (actor_id, txn_type, request_key),
    CHECK (amount_cents > 0),
    FOREIGN KEY (order_id) REFERENCES pn_order(id),
    FOREIGN KEY (actor_id) REFERENCES pn_account(id)
);
CREATE INDEX idx_pn_payment_txn_order ON pn_payment_transaction(order_id, id);

CREATE TABLE pn_order_change (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL,
    change_type VARCHAR(24) NOT NULL,
    old_departure DATE,
    new_departure DATE,
    amount_delta_cents BIGINT NOT NULL DEFAULT 0,
    note VARCHAR(500),
    actor_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (order_id) REFERENCES pn_order(id),
    FOREIGN KEY (actor_id) REFERENCES pn_account(id)
);

CREATE TABLE pn_order_review (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL UNIQUE,
    owner_id BIGINT NOT NULL,
    rating INT NOT NULL,
    comment VARCHAR(1000),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (rating BETWEEN 1 AND 5),
    FOREIGN KEY (order_id) REFERENCES pn_order(id),
    FOREIGN KEY (owner_id) REFERENCES pn_owner(id)
);
