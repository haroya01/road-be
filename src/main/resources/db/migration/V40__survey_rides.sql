CREATE TABLE surveyors (
    device BINARY(16) NOT NULL PRIMARY KEY,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT surveyors_device FOREIGN KEY (device) REFERENCES devices (id) ON DELETE CASCADE
) ENGINE = InnoDB;

CREATE TABLE survey_rides (
    device BINARY(16) NOT NULL,
    ride BINARY(16) NOT NULL,
    line VARCHAR(32) NOT NULL,
    service_day DATE NOT NULL,
    day_kind VARCHAR(8) NOT NULL,
    grade VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    basis VARCHAR(7) NOT NULL,
    PRIMARY KEY (device, ride),
    CONSTRAINT survey_rides_device FOREIGN KEY (device) REFERENCES devices (id) ON DELETE CASCADE
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;

CREATE TABLE survey_stops (
    device BINARY(16) NOT NULL,
    ride BINARY(16) NOT NULL,
    position SMALLINT NOT NULL,
    station VARCHAR(16) NOT NULL,
    toward VARCHAR(16),
    arrived SMALLINT,
    departed SMALLINT,
    stopped BOOLEAN,
    PRIMARY KEY (device, ride, position),
    KEY survey_stops_station (station),
    CONSTRAINT survey_stops_ride FOREIGN KEY (device, ride)
        REFERENCES survey_rides (device, ride) ON DELETE CASCADE
) ENGINE = InnoDB CHARACTER SET ascii COLLATE ascii_bin;
