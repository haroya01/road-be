ALTER TABLE cards
    ADD INDEX cards_author_publication (author, publish_at, id),
    ALGORITHM=INPLACE, LOCK=NONE;
