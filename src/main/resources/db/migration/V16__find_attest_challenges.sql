CREATE TABLE attest_challenges (
    challenge_hash BINARY(32) PRIMARY KEY,
    expires_at DATETIME(6) NOT NULL,
    KEY attest_challenges_expiry (expires_at)
) ENGINE = InnoDB;
