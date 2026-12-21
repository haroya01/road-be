CREATE TABLE finds (
    key_id BINARY(32) NOT NULL,
    quest VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    PRIMARY KEY (key_id, quest),
    CONSTRAINT finds_key FOREIGN KEY (key_id) REFERENCES attest_keys (key_id)
) ENGINE = InnoDB;
