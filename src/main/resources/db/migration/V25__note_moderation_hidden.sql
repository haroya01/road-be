ALTER TABLE cards ADD COLUMN moderation_hidden BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE cards c
JOIN moderation_cases m ON m.kind = 'card' AND m.target = CAST(c.id AS CHAR CHARACTER SET utf8mb4) COLLATE utf8mb4_0900_bin
SET c.moderation_hidden = TRUE WHERE m.hidden_by <> 'NONE';
