CREATE TABLE cards (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    author BINARY(16) NOT NULL,
    request_hash BINARY(32) NOT NULL,
    fingerprint BINARY(32) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    set_label VARCHAR(1000) NOT NULL,
    station_id VARCHAR(32),
    second_station_id VARCHAR(32),
    message VARCHAR(1000),
    show_photos BOOLEAN NOT NULL,
    back_photo_count INT NOT NULL,
    publish_at DATETIME(3) NOT NULL,
    UNIQUE KEY cards_request (request_hash),
    KEY cards_author (author, id),
    KEY cards_station (station_id, publish_at, id),
    KEY cards_publication (publish_at, id),
    CONSTRAINT cards_author_fk FOREIGN KEY (author) REFERENCES devices (id)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

CREATE TABLE card_images (
    card_id BIGINT NOT NULL,
    role VARCHAR(8) NOT NULL,
    position INT NOT NULL,
    jpeg MEDIUMBLOB NOT NULL,
    PRIMARY KEY (card_id, role, position),
    CONSTRAINT card_images_card_fk FOREIGN KEY (card_id) REFERENCES cards (id) ON DELETE CASCADE
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
