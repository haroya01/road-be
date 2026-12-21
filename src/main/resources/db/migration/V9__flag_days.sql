CREATE TABLE flag_days (
    viewer BINARY(16) PRIMARY KEY,
    last_day BIGINT NOT NULL,
    CONSTRAINT flag_days_viewer_fk FOREIGN KEY (viewer) REFERENCES devices (id)
) ENGINE = InnoDB;

CREATE TABLE flag_receipts (
    viewer BINARY(16) NOT NULL,
    flag BIGINT NOT NULL,
    day BIGINT NOT NULL,
    slot VARCHAR(2) NOT NULL,
    received_at BIGINT NOT NULL,
    expires_day BIGINT NOT NULL,
    opened_day BIGINT,
    hidden BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (viewer, flag),
    UNIQUE KEY flag_receipts_slot (viewer, day, slot),
    KEY flag_receipts_waiting (viewer, hidden, opened_day, expires_day),
    KEY flag_receipts_openings (flag, opened_day),
    CONSTRAINT flag_receipts_slot_check CHECK (slot IN ('N1', 'N2', 'F')),
    CONSTRAINT flag_receipts_viewer_fk FOREIGN KEY (viewer) REFERENCES devices (id),
    CONSTRAINT flag_receipts_flag_fk FOREIGN KEY (flag) REFERENCES people_flags (id)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
