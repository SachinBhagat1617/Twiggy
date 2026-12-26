CREATE TABLE allergens (
    code VARCHAR(32) PRIMARY KEY
);

CREATE TABLE dish_allergens (
    dish_id       VARCHAR(32) NOT NULL REFERENCES dishes (id),
    allergen_code VARCHAR(32) NOT NULL REFERENCES allergens (code),
    PRIMARY KEY (dish_id, allergen_code)
);
