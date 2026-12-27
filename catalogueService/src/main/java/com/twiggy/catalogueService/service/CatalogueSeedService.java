package com.twiggy.catalogueService.service;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import com.twiggy.catalogueService.dto.DishInput;
import com.twiggy.catalogueService.dto.RestaurantInput;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Slf4j
public class CatalogueSeedService {

    private static final String UPSERT_RESTAURANT = """
            INSERT INTO restaurants (
                id, name, city, cuisine, description, lat, lng, rating,
                price_band, opens_at, closes_at, is_open, created_at, updated_at
            )
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
            ON CONFLICT (id) DO UPDATE SET
                name = EXCLUDED.name,
                city = EXCLUDED.city,
                cuisine = EXCLUDED.cuisine,
                description = EXCLUDED.description,
                lat = EXCLUDED.lat,
                lng = EXCLUDED.lng,
                rating = EXCLUDED.rating,
                price_band = EXCLUDED.price_band,
                opens_at = EXCLUDED.opens_at,
                closes_at = EXCLUDED.closes_at,
                is_open = EXCLUDED.is_open,
                updated_at = CURRENT_TIMESTAMP
            """;

    private static final String UPSERT_DISH = """
            INSERT INTO dishes (
                id, restaurant_id, name, veg_type, jain_friendly,
                spice_level, price_paise, prep_minutes, rating
            )
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (id) DO UPDATE SET
                restaurant_id = EXCLUDED.restaurant_id,
                name = EXCLUDED.name,
                veg_type = EXCLUDED.veg_type,
                jain_friendly = EXCLUDED.jain_friendly,
                spice_level = EXCLUDED.spice_level,
                price_paise = EXCLUDED.price_paise,
                prep_minutes = EXCLUDED.prep_minutes,
                rating = EXCLUDED.rating
            """;

    private final JdbcTemplate jdbc;

    public CatalogueSeedService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void importCatalogue(RestaurantInput[] restaurants, DishInput[] dishes) {
        if (restaurants == null || dishes == null) {
            throw new IllegalArgumentException("Both dataset files must contain JSON arrays");
        }

        Set<String> restaurantIds = new HashSet<>();
        List<Object[]> restaurantRows = new ArrayList<>(restaurants.length);
        for (RestaurantInput restaurant : restaurants) {
            if (restaurant == null) {
                throw new IllegalArgumentException("Null restaurant in restaurants.json");
            }
            addId(restaurantIds, restaurant.getId(), "restaurant");

            String hours = restaurant.getOpenHours();
            String[] times = hours == null ? new String[0] : hours.split("-", -1);
            if (times.length != 2) {
                throw new IllegalArgumentException("Invalid open_hours for " + restaurant.getId());
            }

            restaurantRows.add(new Object[] {
                    restaurant.getId(), restaurant.getName(), restaurant.getCity(),
                    restaurant.getCuisine(), restaurant.getDescription(), restaurant.getLat(),
                    restaurant.getLng(), restaurant.getRating(), restaurant.getPriceBand(),
                    LocalTime.parse(times[0].trim()), LocalTime.parse(times[1].trim()),
                    restaurant.getOpen()
            });
        }

        Set<String> dishIds = new TreeSet<>();
        Set<String> allergenCodes = new TreeSet<>();
        List<Object[]> dishRows = new ArrayList<>(dishes.length);
        List<Object[]> allergenLinks = new ArrayList<>();

        for (DishInput dish : dishes) {
            if (dish == null) {
                throw new IllegalArgumentException("Null dish in dishes.json");
            }
            String id = dish.getId();
            addId(dishIds, id, "dish");

            if (!restaurantIds.contains(dish.getRestaurantId())) {
                throw new IllegalArgumentException("Missing restaurant for dish " + id);
            }
            if (dish.getPrice() == null || dish.getPrice().signum() < 0) {
                throw new IllegalArgumentException("Invalid price for dish " + id);
            }
            if (dish.getAllergens() == null) {
                throw new IllegalArgumentException("Missing allergens for dish " + id);
            }

            long pricePaise = dish.getPrice().movePointRight(2).longValueExact();
            dishRows.add(new Object[] {
                    id, dish.getRestaurantId(), dish.getName(), dish.getVegType(),
                    dish.getJainFriendly(), dish.getSpiceLevel(), pricePaise,
                    dish.getPrepMinutes(), dish.getRating()
            });

            Set<String> codesForDish = new HashSet<>();
            for (String code : dish.getAllergens()) {
                if (code == null || code.isBlank() || code.length() > 32
                        || !code.equals(code.strip())) {
                    throw new IllegalArgumentException("Invalid allergen code for dish " + id);
                }
                if (codesForDish.add(code)) {
                    allergenCodes.add(code);
                    allergenLinks.add(new Object[] {id, code});
                }
            }
        }

        log.info("Writing {} restaurants, {} dishes, {} allergen codes, and {} links",
                restaurantRows.size(), dishRows.size(), allergenCodes.size(), allergenLinks.size());

        jdbc.batchUpdate(UPSERT_RESTAURANT, restaurantRows);
        jdbc.batchUpdate(
                "INSERT INTO allergens (code) VALUES (?) ON CONFLICT (code) DO NOTHING",
                allergenCodes.stream().map(code -> new Object[] {code}).toList());
        jdbc.batchUpdate(UPSERT_DISH, dishRows);
        jdbc.update("DELETE FROM dish_allergens WHERE dish_id = ANY (?)", statement -> {
            var importedIds = statement.getConnection().createArrayOf("varchar", dishIds.toArray(String[]::new));
            statement.setArray(1, importedIds);
        });
        jdbc.batchUpdate(
                "INSERT INTO dish_allergens (dish_id, allergen_code) VALUES (?, ?)",
                allergenLinks);
    }

    private static void addId(Set<String> ids, String id, String type) {
        if (id == null || id.isBlank() || id.length() > 32) {
            throw new IllegalArgumentException("Invalid " + type + " ID");
        }
        if (!ids.add(id)) {
            throw new IllegalArgumentException("Duplicate " + type + " ID " + id);
        }
    }
}
