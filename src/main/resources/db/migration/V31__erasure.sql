ALTER TABLE reports MODIFY reporter BINARY(16) NULL;

ALTER TABLE ranking_reports
    ADD UNIQUE KEY ranking_report_once (reporter, subject, season_month, category),
    DROP PRIMARY KEY,
    ADD COLUMN id BIGINT AUTO_INCREMENT PRIMARY KEY,
    MODIFY reporter BINARY(16) NULL;

CREATE TABLE case_evidence (
    case_number BINARY(16) NOT NULL,
    position INT NOT NULL,
    body TEXT,
    object_key VARCHAR(128),
    archived_at DATETIME(6) NOT NULL,
    PRIMARY KEY (case_number, position),
    UNIQUE KEY evidence_object (object_key),
    KEY evidence_age (archived_at),
    CONSTRAINT evidence_case FOREIGN KEY (case_number) REFERENCES moderation_cases (case_number) ON DELETE CASCADE
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
