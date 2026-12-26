CREATE TABLE user_chat_summaries (
    user_id               UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    conversation_id       UUID NOT NULL,
    summary_text          VARCHAR(2000) NOT NULL,
    preference_hints_json TEXT NOT NULL,
    revision              BIGINT NOT NULL,
    created_at            TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT statement_timestamp(),
    updated_at            TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT statement_timestamp(),

    PRIMARY KEY (user_id, conversation_id),
    CONSTRAINT chk_user_chat_summaries_revision CHECK (revision >= 0)
);

CREATE INDEX idx_user_chat_summaries_recent
    ON user_chat_summaries (user_id, updated_at DESC, conversation_id);
