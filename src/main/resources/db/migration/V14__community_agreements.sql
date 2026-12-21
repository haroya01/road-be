CREATE TABLE community_agreements (
    post_id BIGINT NOT NULL,
    device_id BINARY(16) NOT NULL,
    PRIMARY KEY (post_id, device_id),
    CONSTRAINT community_agreements_post_fk FOREIGN KEY (post_id) REFERENCES community_posts (id) ON DELETE CASCADE,
    CONSTRAINT community_agreements_device_fk FOREIGN KEY (device_id) REFERENCES devices (id) ON DELETE CASCADE
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

CREATE TABLE community_official_agreements (
    line_id VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    issued_at DATETIME(6) NOT NULL,
    device_id BINARY(16) NOT NULL,
    PRIMARY KEY (line_id, issued_at, device_id),
    KEY community_official_agreements_expiry (issued_at),
    CONSTRAINT community_official_agreements_device_fk FOREIGN KEY (device_id) REFERENCES devices (id) ON DELETE CASCADE
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
