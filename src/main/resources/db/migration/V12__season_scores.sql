CREATE TABLE monthly_scores (
    device BINARY(16) NOT NULL,
    season_month VARCHAR(7) NOT NULL,
    distance DECIMAL(7,1) NOT NULL,
    stations INT NOT NULL,
    day_distance DECIMAL(5,1) NOT NULL,
    day_lines INT NOT NULL,
    prefectures INT NOT NULL,
    visible BOOLEAN NOT NULL,
    PRIMARY KEY (device, season_month),
    KEY monthly_scores_visible (season_month, visible),
    CONSTRAINT monthly_scores_device FOREIGN KEY (device) REFERENCES devices (id)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

CREATE TABLE all_time_scores (
    device BINARY(16) PRIMARY KEY,
    all_time_stations INT NOT NULL,
    CONSTRAINT all_time_scores_device FOREIGN KEY (device) REFERENCES devices (id)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

ALTER TABLE quests ADD UNIQUE KEY quest_month_id (season_month, id);

CREATE TABLE quest_completions (
    device BINARY(16) NOT NULL,
    season_month VARCHAR(7) NOT NULL,
    quest_id VARCHAR(64) NOT NULL,
    PRIMARY KEY (device, season_month, quest_id),
    CONSTRAINT completion_score FOREIGN KEY (device, season_month) REFERENCES monthly_scores (device, season_month),
    CONSTRAINT completion_quest FOREIGN KEY (season_month, quest_id) REFERENCES quests (season_month, id)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
