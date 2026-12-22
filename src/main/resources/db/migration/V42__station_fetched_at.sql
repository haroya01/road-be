ALTER TABLE odpt_station_imports
    ADD COLUMN stations_fetched_at DATETIME(6) NULL,
    ADD COLUMN surveys_fetched_at DATETIME(6) NULL,
    ADD COLUMN timetables_fetched_at DATETIME(6) NULL;
