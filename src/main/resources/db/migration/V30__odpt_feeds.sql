CREATE TABLE odpt_feeds (
    operator_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    challenge BOOLEAN NOT NULL,
    kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    station_pair VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    payload LONGTEXT NOT NULL,
    fresh_until DATETIME(6) NOT NULL,
    discard_at DATETIME(6) NOT NULL,
    PRIMARY KEY (operator_id, challenge, kind, station_pair),
    KEY odpt_feeds_expiry (discard_at)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
