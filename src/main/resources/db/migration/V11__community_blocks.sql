CREATE TABLE community_blocks (
    blocker BINARY(16) NOT NULL,
    blocked BINARY(16) NOT NULL,
    PRIMARY KEY (blocker, blocked),
    CONSTRAINT community_blocks_blocker_fk FOREIGN KEY (blocker) REFERENCES devices (id),
    CONSTRAINT community_blocks_blocked_fk FOREIGN KEY (blocked) REFERENCES devices (id)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
