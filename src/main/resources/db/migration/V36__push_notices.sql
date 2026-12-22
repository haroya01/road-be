CREATE TABLE push_devices (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    token VARCHAR(200) NOT NULL,
    sandbox BOOLEAN NOT NULL,
    device BINARY(16),
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY push_devices_token (token),
    CONSTRAINT push_devices_device FOREIGN KEY (device) REFERENCES devices (id) ON DELETE CASCADE
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;

CREATE TABLE push_notices (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    title VARCHAR(240) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    body VARCHAR(800) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    link VARCHAR(80),
    state VARCHAR(8) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    started_at DATETIME(6),
    finished_at DATETIME(6),
    last_id BIGINT NOT NULL DEFAULT 0,
    max_id BIGINT NOT NULL DEFAULT 0,
    sent INT NOT NULL DEFAULT 0,
    failed INT NOT NULL DEFAULT 0,
    removed INT NOT NULL DEFAULT 0,
    KEY push_notices_state (state, started_at),
    KEY push_notices_created (created_at)
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;
