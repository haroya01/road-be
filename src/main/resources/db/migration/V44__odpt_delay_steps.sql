CREATE TABLE odpt_delay_steps (
    day DATE NOT NULL,
    hour TINYINT NOT NULL,
    railway VARCHAR(96) NOT NULL,
    direction VARCHAR(96) NOT NULL,
    train_type VARCHAR(96) NOT NULL,
    station VARCHAR(16) NOT NULL,
    before_minutes SMALLINT NOT NULL,
    after_minutes SMALLINT NOT NULL,
    challenge BOOLEAN NOT NULL,
    trains INT NOT NULL,
    PRIMARY KEY (day, hour, railway, direction, train_type, station, before_minutes, after_minutes)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
