CREATE TABLE winter_entries (
    device BINARY(16) NOT NULL,
    event_id VARCHAR(32) NOT NULL,
    version INT NOT NULL,
    stations INT NOT NULL,
    participating BOOLEAN NOT NULL,
    winter_public BOOLEAN NOT NULL DEFAULT FALSE,
    featured BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (device, event_id, version),
    KEY winter_participants (event_id, version, participating, stations),
    CONSTRAINT winter_device FOREIGN KEY (device) REFERENCES devices (id),
    CONSTRAINT winter_stations CHECK (stations BETWEEN 0 AND 10000),
    CONSTRAINT winter_featured CHECK (NOT featured OR winter_public)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
