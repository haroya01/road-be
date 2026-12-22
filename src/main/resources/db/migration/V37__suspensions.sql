CREATE TABLE suspensions (
    device BINARY(16) NOT NULL PRIMARY KEY,
    reason VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT suspensions_device FOREIGN KEY (device) REFERENCES devices (id) ON DELETE CASCADE
) ENGINE = InnoDB;

CREATE TABLE apple_bans (
    subject_hash BINARY(32) NOT NULL PRIMARY KEY,
    created_at DATETIME(6) NOT NULL
) ENGINE = InnoDB;
