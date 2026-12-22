CREATE TABLE odpt_station_imports (
    operator_id VARCHAR(32) NOT NULL PRIMARY KEY,
    challenge BOOLEAN NOT NULL,
    stations INT NOT NULL DEFAULT 0,
    surveys INT NOT NULL DEFAULT 0,
    timetables INT NOT NULL DEFAULT 0,
    skipped INT NOT NULL DEFAULT 0,
    changed INT NOT NULL DEFAULT 0
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;

INSERT INTO odpt_station_imports (operator_id, challenge) VALUES
    ('Toei', FALSE),
    ('YokohamaMunicipal', FALSE),
    ('TokyoMetro', FALSE),
    ('TWR', FALSE),
    ('MIR', FALSE),
    ('TamaMonorail', FALSE),
    ('Yurikamome', FALSE),
    ('Odakyu', TRUE),
    ('Keio', TRUE),
    ('JR-East', TRUE),
    ('Tobu', TRUE),
    ('Keikyu', TRUE),
    ('Seibu', TRUE),
    ('Sotetsu', TRUE),
    ('Tokyu', TRUE);

CREATE TABLE odpt_station_info (
    code VARCHAR(255) NOT NULL PRIMARY KEY,
    operator_id VARCHAR(32) NOT NULL,
    station_id VARCHAR(16) NOT NULL,
    service_day VARCHAR(32) NOT NULL,
    revision VARCHAR(160) NOT NULL,
    payload MEDIUMTEXT CHARACTER SET utf8mb4 NOT NULL,
    KEY station_day (station_id, service_day),
    KEY provider (operator_id)
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;
