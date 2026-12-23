CREATE TABLE open_lines (
    line VARCHAR(32) NOT NULL PRIMARY KEY,
    opened_at DATETIME(6) NOT NULL
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;

CREATE TABLE survey_edits (
    line VARCHAR(32) NOT NULL,
    station VARCHAR(16) NOT NULL,
    toward VARCHAR(16) NOT NULL,
    day_kind VARCHAR(8) NOT NULL,
    minute SMALLINT NOT NULL,
    grade VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    fixed SMALLINT,
    PRIMARY KEY (line, station, toward, day_kind, minute, grade)
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;
