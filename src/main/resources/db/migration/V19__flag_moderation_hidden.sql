ALTER TABLE people_flags
    ADD COLUMN moderation_hidden BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE flag_receipts
    ADD COLUMN reported_opened BOOLEAN;
