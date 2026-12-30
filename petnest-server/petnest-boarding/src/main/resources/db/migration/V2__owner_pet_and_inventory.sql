CREATE TABLE pn_owner (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    account_id BIGINT NOT NULL,
    auth_source VARCHAR(16) NOT NULL,
    external_subject VARCHAR(128) NOT NULL,
    phone VARCHAR(32),
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (account_id),
    UNIQUE (auth_source, external_subject),
    FOREIGN KEY (account_id) REFERENCES pn_account(id)
);

CREATE TABLE pn_pet (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    owner_id BIGINT NOT NULL,
    name VARCHAR(64) NOT NULL,
    species VARCHAR(32) NOT NULL,
    breed VARCHAR(64),
    weight_kg DECIMAL(6,2),
    birthday DATE,
    habits VARCHAR(500),
    restrictions VARCHAR(500),
    notes VARCHAR(500),
    active BOOLEAN NOT NULL DEFAULT TRUE,
    version BIGINT NOT NULL DEFAULT 0,
    created_by BIGINT NOT NULL,
    updated_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (weight_kg IS NULL OR weight_kg > 0),
    FOREIGN KEY (owner_id) REFERENCES pn_owner(id),
    FOREIGN KEY (created_by) REFERENCES pn_account(id),
    FOREIGN KEY (updated_by) REFERENCES pn_account(id)
);
CREATE INDEX idx_pn_pet_owner_active ON pn_pet(owner_id, active);

CREATE TABLE pn_room_type (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(32) NOT NULL UNIQUE,
    name VARCHAR(64) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE
);

CREATE TABLE pn_room_type_species (
    room_type_id BIGINT NOT NULL,
    species VARCHAR(32) NOT NULL,
    PRIMARY KEY (room_type_id, species),
    FOREIGN KEY (room_type_id) REFERENCES pn_room_type(id)
);

CREATE TABLE pn_room (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    room_type_id BIGINT NOT NULL,
    code VARCHAR(32) NOT NULL UNIQUE,
    name VARCHAR(64) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    FOREIGN KEY (room_type_id) REFERENCES pn_room_type(id)
);

CREATE TABLE pn_slot (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    room_id BIGINT NOT NULL,
    code VARCHAR(32) NOT NULL UNIQUE,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    live_state VARCHAR(16) NOT NULL DEFAULT 'READY',
    version BIGINT NOT NULL DEFAULT 0,
    FOREIGN KEY (room_id) REFERENCES pn_room(id)
);
CREATE INDEX idx_pn_slot_room_enabled ON pn_slot(room_id, enabled);

CREATE TABLE pn_service_item (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    code VARCHAR(32) NOT NULL UNIQUE,
    name VARCHAR(64) NOT NULL,
    description VARCHAR(500),
    active BOOLEAN NOT NULL DEFAULT TRUE
);
