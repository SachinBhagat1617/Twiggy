CREATE TABLE dishes (
    id            VARCHAR(32)   PRIMARY KEY,
    restaurant_id VARCHAR(32)   NOT NULL REFERENCES restaurants (id),
    name          VARCHAR(120)  NOT NULL,
    veg_type      VARCHAR(8)    NOT NULL CHECK (veg_type IN ('veg', 'egg', 'nonveg')),
    jain_friendly BOOLEAN       NOT NULL,
    spice_level   SMALLINT      NOT NULL CHECK (spice_level BETWEEN 0 AND 5),
    price_paise   BIGINT        NOT NULL CHECK (price_paise >= 0),
    prep_minutes  SMALLINT      NOT NULL CHECK (prep_minutes >= 0),
    rating        NUMERIC(2, 1) NOT NULL CHECK (rating BETWEEN 0 AND 5),

    CONSTRAINT chk_dishes_jain_vegetarian CHECK (NOT jain_friendly OR veg_type = 'veg')
);

CREATE INDEX idx_dishes_restaurant_id ON dishes (restaurant_id);