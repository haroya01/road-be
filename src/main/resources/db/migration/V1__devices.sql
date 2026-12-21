CREATE TABLE devices (
    id BINARY(16) PRIMARY KEY,
    token_hash BINARY(32) NOT NULL,
    nickname VARCHAR(12) NOT NULL,
    nickname_key VARCHAR(255) NOT NULL,
    mark CHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    renamed_at DATETIME(6),
    UNIQUE KEY devices_token_hash (token_hash),
    UNIQUE KEY devices_mark (mark),
    UNIQUE KEY devices_nickname_key (nickname_key)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
