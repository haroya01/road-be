CREATE TABLE ranking_exclusions (
    device BINARY(16) PRIMARY KEY,
    CONSTRAINT ranking_exclusion_device FOREIGN KEY (device) REFERENCES devices (id)
) ENGINE = InnoDB;

ALTER TABLE monthly_scores
    ADD COLUMN completed_count INT NOT NULL DEFAULT 0,
    ADD CONSTRAINT monthly_completed_range CHECK (completed_count BETWEEN 0 AND 3);

UPDATE monthly_scores s
JOIN (
    SELECT device, season_month, COUNT(*) AS completed
    FROM quest_completions
    GROUP BY device, season_month
) c USING (device, season_month)
SET s.completed_count = c.completed;

ALTER TABLE monthly_scores
    ADD INDEX monthly_quest_ranking (season_month, visible, completed_count DESC, device),
    ADD INDEX monthly_quest_before (season_month, visible, completed_count, device DESC);
