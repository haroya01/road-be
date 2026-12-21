CREATE TABLE ranking_reports (
    reporter BINARY(16) NOT NULL,
    subject BINARY(16) NOT NULL,
    season_month VARCHAR(7) NOT NULL,
    category VARCHAR(16) NOT NULL,
    score DECIMAL(7,1) NOT NULL,
    reported_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (reporter, subject, season_month, category),
    CONSTRAINT ranking_report_reporter FOREIGN KEY (reporter) REFERENCES devices (id),
    CONSTRAINT ranking_report_subject FOREIGN KEY (subject) REFERENCES devices (id),
    CONSTRAINT ranking_report_other CHECK (reporter <> subject),
    CONSTRAINT ranking_report_month CHECK ((category = 'allTimeStations') = (season_month = ''))
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

ALTER TABLE monthly_scores
    ADD INDEX monthly_distance (season_month, distance DESC, device),
    ADD INDEX monthly_stations (season_month, stations DESC, device),
    ADD INDEX monthly_day_distance (season_month, day_distance DESC, device),
    ADD INDEX monthly_day_lines (season_month, day_lines DESC, device),
    ADD INDEX monthly_prefectures (season_month, prefectures DESC, device);

ALTER TABLE all_time_scores
    ADD INDEX all_time_stations_ranking (all_time_stations DESC, device);
