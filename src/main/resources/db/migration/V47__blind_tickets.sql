CREATE TABLE observed_keys (
    id CHAR(6) NOT NULL PRIMARY KEY,
    signs_from DATE NOT NULL,
    public_key VARBINARY(512) NOT NULL,
    private_key VARBINARY(2048) NOT NULL
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;

CREATE TABLE observed_spent (
    key_id CHAR(6) NOT NULL,
    message_hash BINARY(32) NOT NULL,
    PRIMARY KEY (key_id, message_hash)
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;

CREATE TABLE observed_minutes (
    line VARCHAR(32) NOT NULL,
    station VARCHAR(16) NOT NULL,
    day_kind VARCHAR(8) NOT NULL,
    toward VARCHAR(16) NOT NULL,
    month DATE NOT NULL,
    minute SMALLINT NOT NULL,
    grade VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    basis VARCHAR(7) NOT NULL,
    days INT NOT NULL,
    PRIMARY KEY (line, station, day_kind, toward, month, minute, grade, basis),
    KEY observed_minutes_month (month)
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;

CREATE TABLE observed_tallies (
    line VARCHAR(32) NOT NULL,
    station VARCHAR(16) NOT NULL,
    day_kind VARCHAR(8) NOT NULL,
    toward VARCHAR(16) NOT NULL,
    month DATE NOT NULL,
    measure VARCHAR(4) NOT NULL,
    band VARCHAR(8) NOT NULL,
    amount INT NOT NULL,
    seen INT NOT NULL,
    PRIMARY KEY (line, station, day_kind, toward, month, measure, band, amount),
    KEY observed_tallies_month (month)
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;
