CREATE TABLE carts (
    id              UUID PRIMARY KEY,
    user_id         UUID NOT NULL UNIQUE,
    restaurant_id   VARCHAR(32),
    revision        BIGINT NOT NULL DEFAULT 0 CHECK (revision >= 0),
    budget_cap_paise BIGINT CHECK (budget_cap_paise >= 0),
    max_eta_minutes INTEGER CHECK (max_eta_minutes >= 0),
    updated_at      TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE cart_items (
    cart_id  UUID NOT NULL REFERENCES carts (id) ON DELETE CASCADE,
    dish_id  VARCHAR(32) NOT NULL,
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (cart_id, dish_id)
);

CREATE TABLE cart_allergen_exclusions (
    cart_id       UUID NOT NULL REFERENCES carts (id) ON DELETE CASCADE,
    allergen_code VARCHAR(32) NOT NULL,
    PRIMARY KEY (cart_id, allergen_code)
);

CREATE TABLE checkout_confirmations (
    id                    UUID PRIMARY KEY,
    cart_id               UUID NOT NULL REFERENCES carts (id),
    user_id               UUID NOT NULL,
    cart_revision         BIGINT NOT NULL CHECK (cart_revision >= 0),
    profile_revision      BIGINT NOT NULL CHECK (profile_revision >= 0),
    quoted_total_paise    BIGINT NOT NULL CHECK (quoted_total_paise >= 0),
    quoted_eta_minutes    INTEGER NOT NULL CHECK (quoted_eta_minutes >= 0),
    created_at            TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    expires_at            TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    stage                 VARCHAR(16) NOT NULL CHECK (stage IN ('INITIAL', 'SECOND_APPROVAL')),
    state                 VARCHAR(12) NOT NULL CHECK (state IN ('ACTIVE', 'SUPERSEDED', 'CONSUMED')),
    consumed_at           TIMESTAMP(6) WITH TIME ZONE,
    prior_confirmation_id UUID UNIQUE REFERENCES checkout_confirmations (id),
    CONSTRAINT checkout_confirmation_valid_window CHECK (expires_at > created_at),
    CONSTRAINT checkout_confirmation_consumption CHECK ((state = 'CONSUMED') = (consumed_at IS NOT NULL)),
    CONSTRAINT checkout_confirmation_stage_link CHECK ((stage = 'SECOND_APPROVAL') = (prior_confirmation_id IS NOT NULL)),
    CONSTRAINT checkout_confirmation_prior_distinct CHECK (prior_confirmation_id <> id)
);

CREATE INDEX checkout_confirmations_cart_revision_idx ON checkout_confirmations (cart_id, cart_revision);

CREATE TABLE checkout_confirmation_items (
    confirmation_id  UUID NOT NULL REFERENCES checkout_confirmations (id) ON DELETE CASCADE,
    dish_id          VARCHAR(32) NOT NULL,
    quantity         INTEGER NOT NULL CHECK (quantity > 0),
    unit_price_paise BIGINT NOT NULL CHECK (unit_price_paise >= 0),
    PRIMARY KEY (confirmation_id, dish_id)
);

CREATE TABLE orders (
    id              UUID PRIMARY KEY,
    user_id         UUID NOT NULL,
    restaurant_id   VARCHAR(32) NOT NULL,
    restaurant_name VARCHAR(120) NOT NULL,
    cart_id         UUID NOT NULL REFERENCES carts (id),
    cart_revision   BIGINT NOT NULL CHECK (cart_revision >= 0),
    confirmation_id UUID NOT NULL UNIQUE REFERENCES checkout_confirmations (id),
    total_paise     BIGINT NOT NULL CHECK (total_paise >= 0),
    currency        CHAR(3) NOT NULL DEFAULT 'INR' CHECK (currency = 'INR'),
    delivery_city   VARCHAR(120) NOT NULL,
    delivery_address_text VARCHAR(500),
    delivery_lat    NUMERIC(9,6) NOT NULL CHECK (delivery_lat BETWEEN -90 AND 90),
    delivery_lng    NUMERIC(9,6) NOT NULL CHECK (delivery_lng BETWEEN -180 AND 180),
    eta_minutes     INTEGER NOT NULL CHECK (eta_minutes >= 0),
    placed_at       TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    cancelled_at    TIMESTAMP(6) WITH TIME ZONE,
    UNIQUE (cart_id, cart_revision),
    CONSTRAINT orders_cancellation_time CHECK (cancelled_at >= placed_at)
);

CREATE INDEX orders_user_placed_at_idx ON orders (user_id, placed_at DESC);

CREATE TABLE order_items (
    order_id         UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    dish_id          VARCHAR(32) NOT NULL,
    dish_name        VARCHAR(120) NOT NULL,
    quantity         INTEGER NOT NULL CHECK (quantity > 0),
    unit_price_paise BIGINT NOT NULL CHECK (unit_price_paise >= 0),
    PRIMARY KEY (order_id, dish_id)
);
