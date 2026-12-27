CREATE TABLE restaurants (
    id          VARCHAR(32)  NOT NULL,
    name        VARCHAR(120) NOT NULL,
    city        VARCHAR(120) NOT NULL,
    cuisine     VARCHAR(120) NOT NULL,
    description VARCHAR(2000),
    lat         NUMERIC(9,6) NOT NULL,
    lng         NUMERIC(9,6) NOT NULL,
    rating      NUMERIC(2,1) NOT NULL,
    price_band  INTEGER      NOT NULL,
    opens_at    TIME(0)      NOT NULL,
    closes_at   TIME(0)      NOT NULL,
    is_open     BOOLEAN      NOT NULL,
    created_at  TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    updated_at  TIMESTAMP(6) WITH TIME ZONE NOT NULL,

    CONSTRAINT pk_restaurants PRIMARY KEY (id),
    CONSTRAINT chk_restaurants_lat CHECK (lat BETWEEN -90 AND 90),
    CONSTRAINT chk_restaurants_lng CHECK (lng BETWEEN -180 AND 180),
    CONSTRAINT chk_restaurants_rating CHECK (rating BETWEEN 0 AND 5),
    CONSTRAINT chk_restaurants_price CHECK (price_band BETWEEN 1 AND 4)
);
