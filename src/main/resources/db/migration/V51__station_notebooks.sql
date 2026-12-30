ALTER TABLE people_flags
    ADD COLUMN stamped BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN written_at BIGINT,
    ADD COLUMN sky_label VARCHAR(160),
    ADD COLUMN effect VARCHAR(8),
    ADD COLUMN night BOOLEAN,
    ADD COLUMN intensity VARCHAR(8),
    ADD COLUMN credit VARCHAR(16),
    ADD KEY people_flags_writer_day (author, created_at, station);

CREATE TABLE flag_hides (
    viewer BINARY(16) NOT NULL,
    flag BIGINT NOT NULL,
    reported BOOLEAN NOT NULL,
    PRIMARY KEY (viewer, flag),
    KEY flag_hides_reports (flag, reported),
    CONSTRAINT flag_hides_viewer_fk FOREIGN KEY (viewer) REFERENCES devices (id) ON DELETE CASCADE,
    CONSTRAINT flag_hides_flag_fk FOREIGN KEY (flag) REFERENCES people_flags (id) ON DELETE CASCADE
) ENGINE = InnoDB;
