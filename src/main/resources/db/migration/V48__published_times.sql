CREATE TABLE published_times (
    line VARCHAR(32) NOT NULL,
    station VARCHAR(16) NOT NULL,
    toward VARCHAR(16) NOT NULL,
    day_kind VARCHAR(8) NOT NULL,
    position INT NOT NULL,
    minute SMALLINT NOT NULL,
    grade VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    days INT NOT NULL,
    PRIMARY KEY (line, station, toward, day_kind, position)
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;
