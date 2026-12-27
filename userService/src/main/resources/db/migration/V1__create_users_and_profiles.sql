CREATE TABLE users (
    id           UUID PRIMARY KEY,
    account_type VARCHAR(16) NOT NULL,
    created_at   TIMESTAMP(6) WITH TIME ZONE NOT NULL,

    CONSTRAINT chk_users_account_type CHECK (account_type IN ('REGISTERED', 'EVAL'))
);

CREATE TABLE user_profiles (
    user_id              UUID PRIMARY KEY REFERENCES users (id),
    city                 VARCHAR(120) NOT NULL,
    address_text         VARCHAR(500),
    lat                  NUMERIC(9,6),
    lng                  NUMERIC(9,6),
    diet                 VARCHAR(16) NOT NULL,
    default_budget_paise BIGINT NOT NULL,
    version              BIGINT NOT NULL,
    updated_at           TIMESTAMP(6) WITH TIME ZONE NOT NULL,

    CONSTRAINT chk_user_profiles_diet CHECK (diet IN ('veg', 'jain', 'eggetarian', 'nonveg')),
    CONSTRAINT chk_user_profiles_budget CHECK (default_budget_paise >= 0),
    CONSTRAINT chk_user_profiles_coordinates CHECK (
        (lat IS NULL AND lng IS NULL)
        OR (lat IS NOT NULL AND lng IS NOT NULL AND lat BETWEEN -90 AND 90 AND lng BETWEEN -180 AND 180)
    )
);

CREATE TABLE profile_allergens (
    user_id       UUID NOT NULL REFERENCES user_profiles (user_id),
    allergen_code VARCHAR(32) NOT NULL,
    PRIMARY KEY (user_id, allergen_code)
);
