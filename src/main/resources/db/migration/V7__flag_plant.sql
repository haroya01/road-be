CREATE TABLE people_flags (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    author BINARY(16) NOT NULL,
    request_hash BINARY(32) NOT NULL,
    station VARCHAR(32) NOT NULL,
    title VARCHAR(600) NOT NULL,
    body VARCHAR(2800) NOT NULL,
    photo_hash BINARY(32),
    created_at DATETIME(6) NOT NULL,
    UNIQUE KEY people_flags_request (request_hash),
    KEY people_flags_author (author, id),
    KEY people_flags_station (station, id),
    CONSTRAINT people_flags_author_fk FOREIGN KEY (author) REFERENCES devices (id)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

CREATE TABLE flag_photos (
    flag BIGINT PRIMARY KEY,
    jpeg MEDIUMBLOB NOT NULL,
    CONSTRAINT flag_photos_flag_fk FOREIGN KEY (flag) REFERENCES people_flags (id)
) ENGINE = InnoDB;
