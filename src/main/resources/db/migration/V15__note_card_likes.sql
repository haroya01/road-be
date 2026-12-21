CREATE TABLE card_likes (
    card_id BIGINT NOT NULL,
    device_id BINARY(16) NOT NULL,
    PRIMARY KEY (card_id, device_id),
    CONSTRAINT card_likes_card_fk FOREIGN KEY (card_id) REFERENCES cards (id) ON DELETE CASCADE,
    CONSTRAINT card_likes_device_fk FOREIGN KEY (device_id) REFERENCES devices (id)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
