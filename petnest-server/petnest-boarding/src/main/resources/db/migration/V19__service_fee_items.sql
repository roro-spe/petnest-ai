CREATE TABLE pn_service_fee_item (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(32) NOT NULL UNIQUE,
    name VARCHAR(64) NOT NULL,
    price_cents BIGINT NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    note VARCHAR(200),
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (price_cents > 0 AND price_cents <= 100000000),
    FOREIGN KEY (created_by) REFERENCES pn_account(id)
);

CREATE TABLE pn_order_fee_item (
    order_id BIGINT NOT NULL,
    fee_item_id BIGINT,
    code VARCHAR(32) NOT NULL,
    name VARCHAR(64) NOT NULL,
    price_cents BIGINT NOT NULL,
    PRIMARY KEY (order_id, code),
    CHECK (price_cents > 0),
    FOREIGN KEY (order_id) REFERENCES pn_order(id)
);
