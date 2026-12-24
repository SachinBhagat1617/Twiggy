CREATE TABLE restaurants (
    id          VARCHAR2(32 CHAR)   NOT NULL,
    name        VARCHAR2(120 CHAR)  NOT NULL,
    city        VARCHAR2(120 CHAR)  NOT NULL,
    cuisine     VARCHAR2(120 CHAR)  NOT NULL,
    description VARCHAR2(2000 CHAR),
    lat         NUMBER(9,6)         NOT NULL,
    lng         NUMBER(9,6)         NOT NULL,
    rating      NUMBER(2,1)         NOT NULL,
    price_band  NUMBER(10,0)        NOT NULL,
    opens_at    TIMESTAMP(0)        NOT NULL,
    closes_at   TIMESTAMP(0)        NOT NULL,
    is_open     NUMBER(10,0)        NOT NULL,
    created_at  TIMESTAMP(9) WITH TIME ZONE NOT NULL,
    updated_at  TIMESTAMP(9) WITH TIME ZONE NOT NULL,

    CONSTRAINT pk_restaurants PRIMARY KEY (id),
    CONSTRAINT chk_restaurants_lat CHECK (lat BETWEEN -90 AND 90),
    CONSTRAINT chk_restaurants_lng CHECK (lng BETWEEN -180 AND 180),
    CONSTRAINT chk_restaurants_rating CHECK (rating BETWEEN 0 AND 5),
    CONSTRAINT chk_restaurants_price CHECK (price_band BETWEEN 1 AND 4),
    CONSTRAINT chk_restaurants_open CHECK (is_open IN (0, 1))
);