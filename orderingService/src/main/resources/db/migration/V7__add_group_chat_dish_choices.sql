ALTER TABLE group_chat_messages
    ADD COLUMN suggested_dish_ids VARCHAR(32)[],
    ADD CONSTRAINT group_chat_dish_choices_check CHECK (
        suggested_dish_ids IS NULL
        OR (kind = 'GENIE' AND recipient_id IS NOT NULL AND suggested_dish_id IS NULL
            AND cardinality(suggested_dish_ids) BETWEEN 1 AND 3
            AND array_position(suggested_dish_ids, NULL) IS NULL)
    );
