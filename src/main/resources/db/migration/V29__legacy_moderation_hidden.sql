ALTER TABLE notes ADD COLUMN moderation_hidden BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE notes n
JOIN moderation_cases m ON m.kind = 'note' AND m.target = CAST(n.id AS CHAR CHARACTER SET utf8mb4) COLLATE utf8mb4_0900_bin
SET n.moderation_hidden = TRUE WHERE m.hidden_by <> 'NONE';
