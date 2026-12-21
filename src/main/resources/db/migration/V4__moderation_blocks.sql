CREATE TABLE blocks (
    blocker BINARY(16) NOT NULL,
    blocked BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (blocker, blocked),
    KEY blocks_page (blocker, created_at, blocked),
    CONSTRAINT blocks_blocker_fk FOREIGN KEY (blocker) REFERENCES devices (id),
    CONSTRAINT blocks_blocked_fk FOREIGN KEY (blocked) REFERENCES devices (id)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
