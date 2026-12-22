CREATE TABLE odpt_delays (
    line VARCHAR(16) NOT NULL,
    bucket DATETIME(6) NOT NULL,
    railway VARCHAR(96) NOT NULL,
    direction VARCHAR(96) NOT NULL,
    challenge BOOLEAN NOT NULL,
    train_count INT NOT NULL,
    delay_count INT NOT NULL,
    median_seconds DOUBLE,
    p90_seconds INT,
    delayed_ratio DOUBLE,
    max_seconds INT,
    observed_at DATETIME(6) NOT NULL,
    PRIMARY KEY (line, bucket, railway, direction),
    KEY odpt_delays_expiry (observed_at),
    KEY odpt_delays_challenge (challenge, observed_at)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
