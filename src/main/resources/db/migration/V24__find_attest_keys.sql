CREATE TABLE attest_keys (
    key_id BINARY(32) PRIMARY KEY,
    public_key VARBINARY(128) NOT NULL,
    sign_count BIGINT NOT NULL,
    environment VARCHAR(11) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    registered_at DATETIME(6) NOT NULL
) ENGINE = InnoDB;
