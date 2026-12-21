CREATE TABLE season_categories (
    season_month VARCHAR(7) NOT NULL,
    category VARCHAR(16) NOT NULL,
    display_order INT NOT NULL,
    PRIMARY KEY (season_month, category),
    UNIQUE KEY season_category_order (season_month, display_order)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

CREATE TABLE quests (
    id VARCHAR(64) PRIMARY KEY,
    season_month VARCHAR(7) NOT NULL,
    display_order INT NOT NULL,
    title VARCHAR(40) NOT NULL,
    note VARCHAR(200),
    kind VARCHAR(16) NOT NULL,
    target VARCHAR(80),
    amount INT,
    UNIQUE KEY quest_order (season_month, display_order),
    CONSTRAINT quest_position CHECK (display_order BETWEEN 1 AND 3)
) ENGINE = InnoDB CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;

INSERT INTO season_categories (season_month, category, display_order)
WITH RECURSIVE months AS (
    SELECT DATE '2026-11-01' AS first_day
    UNION ALL
    SELECT first_day + INTERVAL 1 MONTH FROM months WHERE first_day < '2027-12-01'
)
SELECT DATE_FORMAT(first_day, '%Y-%m'), 'stations', 1 FROM months
UNION ALL
SELECT DATE_FORMAT(first_day, '%Y-%m'), 'dayDistance', 2 FROM months;

INSERT INTO quests (id, season_month, display_order, title, note, kind, target, amount)
WITH months AS (SELECT season_month AS m FROM season_categories WHERE display_order = 1)
SELECT CONCAT(m, '-odakyu'), m, 1, '小田急線に乗る', '小田原線', 'rideLine', '小田急電鉄/小田原線', NULL FROM months
UNION ALL
SELECT CONCAT(m, '-distance'), m, 2, '100km乗る', NULL, 'distance', NULL, 100 FROM months
WHERE m IN ('2026-12', '2027-01')
UNION ALL
SELECT CONCAT(m, '-ten'), m, 2, '10駅で降りる', NULL, 'visitStations', NULL, 10 FROM months
WHERE m NOT IN ('2026-12', '2027-01')
UNION ALL
SELECT CONCAT(m, '-kanagawa'), m, 3, '神奈川県で降りる', NULL, 'visitPrefecture', '神奈川県', NULL FROM months;
