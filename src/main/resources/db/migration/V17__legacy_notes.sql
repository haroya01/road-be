CREATE TABLE notes (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    device_id BINARY(16) NOT NULL,
    parent_id BIGINT,
    station_id VARCHAR(32),
    category VARCHAR(16) NOT NULL,
    line_id VARCHAR(32),
    body VARCHAR(2800) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    KEY notes_thread (parent_id, id),
    KEY notes_feed (parent_id, category, id),
    KEY notes_station (station_id, parent_id, id),
    KEY notes_author (device_id, id),
    CONSTRAINT notes_device_fk FOREIGN KEY (device_id) REFERENCES devices (id),
    CONSTRAINT notes_parent_fk FOREIGN KEY (parent_id) REFERENCES notes (id) ON DELETE CASCADE
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

CREATE TABLE note_likes (
    note_id BIGINT NOT NULL,
    device_id BINARY(16) NOT NULL,
    PRIMARY KEY (note_id, device_id),
    CONSTRAINT note_likes_note_fk FOREIGN KEY (note_id) REFERENCES notes (id) ON DELETE CASCADE,
    CONSTRAINT note_likes_device_fk FOREIGN KEY (device_id) REFERENCES devices (id)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
