CREATE TABLE community_posts (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    device_id BINARY(16) NOT NULL,
    post_number BIGINT NOT NULL,
    parent_id BIGINT,
    line_id VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    kind VARCHAR(8) NOT NULL,
    status VARCHAR(8),
    body VARCHAR(2000) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    UNIQUE KEY community_posts_device_number (device_id, post_number),
    KEY community_posts_thread (parent_id, id),
    KEY community_posts_line (line_id, parent_id, id),
    KEY community_posts_expiry (expires_at),
    CONSTRAINT community_posts_device_fk FOREIGN KEY (device_id) REFERENCES devices (id),
    CONSTRAINT community_posts_parent_fk FOREIGN KEY (parent_id) REFERENCES community_posts (id) ON DELETE CASCADE
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
