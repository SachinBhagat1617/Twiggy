CREATE TABLE user_credentials (
    user_id          UUID PRIMARY KEY REFERENCES users (id),
    email_normalized VARCHAR(254) NOT NULL,
    password_hash    VARCHAR(255) NOT NULL,

    CONSTRAINT uq_user_credentials_email_normalized UNIQUE (email_normalized)
);
