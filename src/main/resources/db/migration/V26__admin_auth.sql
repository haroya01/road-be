CREATE TABLE admin_operator (
    id INT PRIMARY KEY CHECK (id = 1),
    handle VARBINARY(32) NOT NULL,
    generation BIGINT NOT NULL,
    state VARCHAR(20) NOT NULL,
    lease_until DATETIME(6)
);

INSERT INTO admin_operator (id, handle, generation, state)
VALUES (1, RANDOM_BYTES(32), 0, 'NEW');

CREATE TABLE admin_credentials (
    credential_id VARBINARY(1023) PRIMARY KEY,
    generation BIGINT NOT NULL UNIQUE,
    public_key LONGBLOB NOT NULL,
    attestation LONGBLOB NOT NULL,
    client_data LONGBLOB NOT NULL,
    transports VARCHAR(255) NOT NULL,
    signature_count BIGINT NOT NULL,
    backup_eligible BOOLEAN NOT NULL,
    backed_up BOOLEAN NOT NULL,
    created_at DATETIME(6) NOT NULL,
    used_at DATETIME(6) NOT NULL
);

CREATE TABLE admin_approvals (
    id VARCHAR(36) PRIMARY KEY,
    purpose VARCHAR(20) NOT NULL,
    consumed_at DATETIME(6) NOT NULL
);

CREATE TABLE admin_audit (
    operation_id VARCHAR(36) PRIMARY KEY,
    operator_id INT NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    target_ref VARCHAR(100) NOT NULL,
    action VARCHAR(40) NOT NULL,
    reason VARCHAR(40) NOT NULL,
    previous_result VARCHAR(40) NOT NULL,
    outcome VARCHAR(40) NOT NULL,
    INDEX admin_audit_time (occurred_at)
);
