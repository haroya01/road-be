CREATE TABLE apple_identities (
    subject_hash BINARY(32) PRIMARY KEY,
    device BINARY(16),
    ticket_hash BINARY(32),
    expires_at BIGINT,
    ciphertext VARBINARY(4124),
    authorized_at BIGINT NOT NULL,
    UNIQUE KEY apple_device (device),
    UNIQUE KEY apple_ticket (ticket_hash),
    KEY apple_expiry (expires_at),
    FOREIGN KEY (device) REFERENCES devices(id) ON DELETE CASCADE,
    CHECK ((device IS NULL AND ticket_hash IS NOT NULL AND expires_at IS NOT NULL)
        OR (device IS NOT NULL AND ticket_hash IS NULL AND expires_at IS NULL))
) ENGINE = InnoDB;

CREATE TABLE apple_revocations (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    ciphertext VARBINARY(4124) NOT NULL,
    retry_at BIGINT NOT NULL,
    expires_at BIGINT NOT NULL,
    KEY apple_due (retry_at),
    KEY apple_deadline (expires_at)
) ENGINE = InnoDB;

CREATE TABLE apple_receipts (
    event_hash BINARY(32) PRIMARY KEY,
    expires_at BIGINT NOT NULL,
    KEY apple_receipt_expiry (expires_at)
) ENGINE = InnoDB;
