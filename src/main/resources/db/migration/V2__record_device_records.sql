CREATE TABLE device_records (
    device BINARY(16) PRIMARY KEY,
    ridden JSON NOT NULL,
    visited JSON NOT NULL,
    journeys JSON NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    revision BIGINT NOT NULL,
    CONSTRAINT device_records_device FOREIGN KEY (device) REFERENCES devices (id)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;
