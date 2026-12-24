CREATE TABLE handled_recordings (
    name VARCHAR(80) NOT NULL PRIMARY KEY,
    handled_at DATETIME(6) NOT NULL
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;
