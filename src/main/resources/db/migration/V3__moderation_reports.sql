CREATE TABLE reports (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    reporter BINARY(16) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    target VARCHAR(64) NOT NULL,
    reason VARCHAR(32),
    note VARCHAR(5000),
    created_at DATETIME(6) NOT NULL,
    UNIQUE KEY reports_reporter_kind_target (reporter, kind, target),
    CONSTRAINT reports_reporter_fk FOREIGN KEY (reporter) REFERENCES devices (id)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
