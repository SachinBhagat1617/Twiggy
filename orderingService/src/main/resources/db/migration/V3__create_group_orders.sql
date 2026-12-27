CREATE TABLE group_carts (
    id                    UUID PRIMARY KEY,
    host_user_id          UUID NOT NULL,
    restaurant_id         VARCHAR(32) NOT NULL,
    delivery_city         VARCHAR(120) NOT NULL,
    delivery_address_text VARCHAR(500),
    delivery_lat          NUMERIC(9,6) NOT NULL CHECK (delivery_lat BETWEEN -90 AND 90),
    delivery_lng          NUMERIC(9,6) NOT NULL CHECK (delivery_lng BETWEEN -180 AND 180),
    budget_cap_paise      BIGINT CHECK (budget_cap_paise >= 0),
    max_eta_minutes       INTEGER CHECK (max_eta_minutes >= 0),
    revision              BIGINT NOT NULL CHECK (revision >= 0),
    status                VARCHAR(12) NOT NULL CHECK (status IN ('OPEN', 'ORDERED')),
    created_at            TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    updated_at            TIMESTAMP(6) WITH TIME ZONE NOT NULL
);

CREATE TABLE group_cart_members (
    group_cart_id UUID NOT NULL REFERENCES group_carts (id) ON DELETE CASCADE,
    user_id       UUID NOT NULL,
    joined_at     TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    PRIMARY KEY (group_cart_id, user_id)
);

CREATE TABLE group_cart_items (
    group_cart_id  UUID NOT NULL,
    member_user_id UUID NOT NULL,
    dish_id        VARCHAR(32) NOT NULL,
    quantity       INTEGER NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (group_cart_id, member_user_id, dish_id),
    FOREIGN KEY (group_cart_id, member_user_id) REFERENCES group_cart_members (group_cart_id, user_id) ON DELETE CASCADE
);

CREATE TABLE group_cart_invites (
    id            UUID PRIMARY KEY,
    group_cart_id UUID NOT NULL REFERENCES group_carts (id) ON DELETE CASCADE,
    token_digest  VARCHAR(64) NOT NULL UNIQUE,
    expires_at    TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    revoked_at    TIMESTAMP(6) WITH TIME ZONE
);

CREATE INDEX group_cart_invites_cart_idx ON group_cart_invites (group_cart_id);

ALTER TABLE checkout_confirmations
    ALTER COLUMN cart_id DROP NOT NULL,
    ADD COLUMN group_cart_id UUID REFERENCES group_carts (id),
    ADD COLUMN member_profile_versions_json TEXT,
    ADD CONSTRAINT checkout_confirmation_one_cart CHECK ((cart_id IS NOT NULL) <> (group_cart_id IS NOT NULL)),
    ADD CONSTRAINT checkout_confirmation_group_profiles CHECK (
        (group_cart_id IS NOT NULL) = (member_profile_versions_json IS NOT NULL)
    );

CREATE INDEX checkout_confirmations_group_revision_idx ON checkout_confirmations (group_cart_id, cart_revision)
    WHERE group_cart_id IS NOT NULL;

ALTER TABLE orders
    ALTER COLUMN cart_id DROP NOT NULL,
    ADD COLUMN group_cart_id UUID UNIQUE REFERENCES group_carts (id),
    ADD CONSTRAINT orders_one_cart CHECK ((cart_id IS NOT NULL) <> (group_cart_id IS NOT NULL));
