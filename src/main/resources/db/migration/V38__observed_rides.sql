CREATE TABLE observed_tickets (
    ticket_hash BINARY(32) NOT NULL PRIMARY KEY,
    expires_on DATE NOT NULL,
    KEY observed_tickets_expiry (expires_on)
) ENGINE = InnoDB;

CREATE TABLE observed_grants (
    key_hash BINARY(32) NOT NULL,
    granted_on DATE NOT NULL,
    granted INT NOT NULL,
    PRIMARY KEY (key_hash, granted_on),
    KEY observed_grants_day (granted_on)
) ENGINE = InnoDB;

CREATE TABLE observed_times (
    line VARCHAR(32) NOT NULL,
    station VARCHAR(16) NOT NULL,
    day_kind VARCHAR(8) NOT NULL,
    toward VARCHAR(16) NOT NULL,
    service_day DATE NOT NULL,
    minute SMALLINT NOT NULL,
    grade VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    basis VARCHAR(7) NOT NULL,
    seen INT NOT NULL,
    PRIMARY KEY (line, station, day_kind, toward, service_day, minute, grade, basis),
    KEY observed_times_day (service_day)
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;

CREATE TABLE observed_runs (
    line VARCHAR(32) NOT NULL,
    from_station VARCHAR(16) NOT NULL,
    to_station VARCHAR(16) NOT NULL,
    from_stop BOOLEAN NOT NULL,
    to_stop BOOLEAN NOT NULL,
    day_kind VARCHAR(8) NOT NULL,
    band VARCHAR(8) NOT NULL,
    grade VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    basis VARCHAR(7) NOT NULL,
    seconds INT NOT NULL,
    seen INT NOT NULL,
    PRIMARY KEY (line, from_station, to_station, from_stop, to_stop, day_kind, band, grade, basis, seconds)
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;
