ALTER TABLE community_posts ADD COLUMN moderation_hidden BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE reports
    ADD COLUMN round_no BIGINT NOT NULL DEFAULT 1,
    DROP INDEX reports_kind_target,
    ADD INDEX reports_kind_target_round (kind, target, round_no, id);

CREATE TABLE moderation_cases (
    case_number BINARY(16) PRIMARY KEY,
    kind VARCHAR(16) NOT NULL,
    target VARCHAR(64) NOT NULL,
    total_count BIGINT NOT NULL,
    pending_count BIGINT NOT NULL,
    first_at DATETIME(6),
    last_at DATETIME(6),
    round_no BIGINT NOT NULL,
    version BIGINT NOT NULL,
    hidden_by VARCHAR(16) NOT NULL,
    hidden_at DATETIME(6),
    UNIQUE KEY moderation_cases_target (kind, target),
    KEY moderation_cases_pending (first_at, case_number),
    KEY moderation_cases_hidden (hidden_at, case_number)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

CREATE TABLE moderation_decisions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    case_number BINARY(16) NOT NULL,
    round_no BIGINT NOT NULL,
    decision VARCHAR(16) NOT NULL,
    previous_hidden_by VARCHAR(16) NOT NULL,
    decided_at DATETIME(6) NOT NULL,
    UNIQUE KEY moderation_decisions_round (case_number, round_no)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

INSERT INTO moderation_cases
    (case_number, kind, target, total_count, pending_count, first_at, last_at,
     round_no, version, hidden_by, hidden_at)
SELECT RANDOM_BYTES(16), kind, target, COUNT(*), COUNT(*), MIN(created_at), MAX(created_at),
       1, COUNT(*), IF(COUNT(*) >= 4, 'AUTO', 'NONE'), IF(COUNT(*) >= 4, UTC_TIMESTAMP(6), NULL)
FROM reports GROUP BY kind, target;

UPDATE devices d
JOIN moderation_cases c ON c.kind = 'profile' AND c.target = CONVERT(d.mark USING utf8mb4) COLLATE utf8mb4_0900_bin
SET d.moderation_hidden = TRUE WHERE c.hidden_by = 'AUTO';

UPDATE community_posts p
JOIN moderation_cases c ON c.kind = 'community' AND c.target = CAST(p.id AS CHAR CHARACTER SET utf8mb4) COLLATE utf8mb4_0900_bin
SET p.moderation_hidden = TRUE WHERE c.hidden_by = 'AUTO';

UPDATE people_flags f
JOIN moderation_cases c ON c.kind = 'flag' AND c.target = CAST(f.id AS CHAR CHARACTER SET utf8mb4) COLLATE utf8mb4_0900_bin
SET f.moderation_hidden = TRUE WHERE c.hidden_by = 'AUTO';
