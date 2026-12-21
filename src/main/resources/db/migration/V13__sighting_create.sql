CREATE TABLE sightings (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    device_id BINARY(16) NOT NULL,
    type_id VARCHAR(80) NOT NULL,
    taken_at DATETIME(6),
    submitted_at DATETIME(6) NOT NULL,
    submission_day DATE NOT NULL,
    daily_number INT NOT NULL,
    UNIQUE KEY sightings_device_type (device_id, type_id),
    UNIQUE KEY sightings_daily_number (device_id, submission_day, daily_number),
    KEY sightings_mine (device_id, submitted_at, id),
    CONSTRAINT sightings_device_fk FOREIGN KEY (device_id) REFERENCES devices (id)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

CREATE TABLE sighting_photos (
    sighting BIGINT PRIMARY KEY,
    jpeg MEDIUMBLOB NOT NULL,
    thumbnail MEDIUMBLOB NOT NULL,
    CONSTRAINT sighting_photos_fk FOREIGN KEY (sighting) REFERENCES sightings (id)
) ENGINE = InnoDB;
