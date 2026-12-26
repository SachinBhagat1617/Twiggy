package com.twiggy.orderingService.integration;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.twiggy.orderingService.domain.OrderingData.Cart;
import com.twiggy.orderingService.domain.OrderingData.Line;
import com.twiggy.orderingService.domain.OrderingData.PricedCart;
import com.twiggy.orderingService.domain.OrderingData.Profile;
import com.twiggy.orderingService.domain.OrderingException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Service
public class OrderingPolicy {

    // The mean restaurant coordinates in each city of the supplied dataset.
    private static final Map<String, DeliveryLocation> EVAL_LOCATIONS = Map.of(
            "bengaluru", new DeliveryLocation("12.968013", "77.587095"),
            "mumbai", new DeliveryLocation("19.058968", "72.878222"),
            "delhi", new DeliveryLocation("28.622484", "77.214566"),
            "hyderabad", new DeliveryLocation("17.389228", "78.480361"),
            "pune", new DeliveryLocation("18.511590", "73.874473"),
            "chennai", new DeliveryLocation("13.068929", "80.274671"));
    private static final Set<String> DIETS = Set.of("veg", "jain", "eggetarian", "nonveg");
    private static final Set<String> DISH_TYPES = Set.of("veg", "egg", "nonveg");

    private final RestClient user;
    private final RestClient catalogue;

    public OrderingPolicy(@Qualifier("orderingUpstreamClientBuilder") RestClient.Builder client,
                          @Value("${twiggy.ordering.user-url:http://localhost:8082}") String userUrl,
                          @Value("${twiggy.ordering.catalogue-url:http://localhost:8081}") String catalogueUrl) {
        user = client.clone().baseUrl(userUrl).build();
        catalogue = client.clone().baseUrl(catalogueUrl).build();
    }

    public Profile fetchProfile(UUID userId, String bearerToken) {
        ProfilePayload payload;
        try {
            payload = user.get().uri("/internal/profiles/me")
                    .headers(headers -> headers.setBearerAuth(bearerToken))
                    .accept(MediaType.APPLICATION_JSON).retrieve().body(ProfilePayload.class);
        } catch (RestClientResponseException exception) {
            int status = exception.getStatusCode().value();
            if (status == 401 || status == 403 || status == 404) {
                throw new OrderingException(401, "ACCOUNT_UNAVAILABLE", "User account is unavailable");
            }
            throw unavailable("USER_UNAVAILABLE", "Could not verify the current user profile");
        } catch (RestClientException exception) {
            throw unavailable("USER_UNAVAILABLE", "Could not verify the current user profile");
        }

        if (payload == null || !userId.equals(payload.userId()) || payload.profileRevision() == null
                || payload.profileRevision() < 0 || payload.diet() == null || !DIETS.contains(payload.diet())
                || payload.city() == null || payload.city().isBlank() || payload.budget() == null
                || payload.budget().signum() < 0 || payload.allergens() == null
                || payload.allergens().stream().anyMatch(code -> code == null || code.isBlank())
                || (payload.lat() == null) != (payload.lng() == null)) {
            throw unavailable("USER_UNAVAILABLE", "User profile data is incomplete");
        }
        try {
            return new Profile(payload.profileRevision(), payload.city(), payload.addressText(), payload.lat(), payload.lng(),
                    payload.diet(), Set.copyOf(payload.allergens()), payload.budget().movePointRight(2).longValueExact(),
                    Boolean.TRUE.equals(payload.evaluator()));
        } catch (ArithmeticException exception) {
            throw unavailable("USER_UNAVAILABLE", "User profile budget is invalid");
        }
    }

    public PricedCart evaluate(Cart cart, Profile profile, boolean checkout, boolean enforce) {
        DeliveryLocation location = deliveryLocation(profile);
        Set<String> cartExclusions = enforce ? cart.excludeAllergens() : Set.of();
        if (cart.items().isEmpty() && cartExclusions.isEmpty()) {
            return emptyCart(location);
        }
        QuotePayload quote = requestQuote(cart.items().keySet(), cartExclusions, location);
        if (!quote.unknownExcludedAllergens().isEmpty()) {
            throw new OrderingException(400, "INVALID_ALLERGEN", "A cart exclusion is not a known allergen code");
        }
        if (!quote.missingDishIds().isEmpty()) {
            throw new OrderingException(404, "DISH_NOT_FOUND", "A cart dish is no longer in the catalogue");
        }
        if (cart.items().isEmpty()) {
            return emptyCart(location);
        }

        Map<String, DishPayload> byId = new HashMap<>();
        for (DishPayload dish : quote.dishes()) {
            verifyDishFact(dish);
            if (!cart.items().containsKey(dish.dishId()) || byId.put(dish.dishId(), dish) != null) {
                throw unavailable("CATALOGUE_UNAVAILABLE", "Catalogue returned inconsistent cart dishes");
            }
        }
        if (byId.size() != cart.items().size()) {
            throw unavailable("CATALOGUE_UNAVAILABLE", "Catalogue returned incomplete cart dishes");
        }

        RestaurantPayload restaurant = quote.dishes().getFirst().restaurant();
        Set<String> excluded = new HashSet<>();
        profile.allergens().forEach(code -> excluded.add(normalize(code)));
        cart.excludeAllergens().forEach(code -> excluded.add(normalize(code)));
        List<Line> lines = new ArrayList<>();
        int prep = 0;
        long total = 0;
        for (String dishId : cart.items().keySet().stream().sorted().toList()) {
            DishPayload dish = byId.get(dishId);
            if (!restaurant.equals(dish.restaurant()) || (cart.restaurantId() != null
                    && !cart.restaurantId().equals(restaurant.restaurantId()))) {
                throw new OrderingException(409, "CART_RESTAURANT_MISMATCH", "A cart can contain dishes from only one restaurant");
            }
            if (enforce) {
                checkEligibility(dish, profile, excluded);
            }
            int quantity = cart.items().get(dishId);
            if (quantity <= 0) {
                throw new OrderingException(400, "INVALID_QUANTITY", "Cart quantity must be positive");
            }
            lines.add(new Line(dish.dishId(), dish.name(), quantity, dish.pricePaise()));
            prep = Math.max(prep, dish.prepMinutes());
            total = addLineTotal(total, dish.pricePaise(), quantity);
        }

        Integer eta = deliveryEta(location, restaurant, prep);
        if (enforce) {
            checkLimits(cart, profile, checkout, total, eta);
        }
        return new PricedCart(restaurant.restaurantId(), restaurant.name(), total, eta,
                location == null ? null : location.lat(), location == null ? null : location.lng(), List.copyOf(lines));
    }

    private QuotePayload requestQuote(Set<String> dishIds, Set<String> exclusions, DeliveryLocation location) {
        var payload = new QuoteRequest(dishIds, exclusions,
                location == null ? null : location.lat(), location == null ? null : location.lng());
        QuotePayload quote;
        try {
            quote = catalogue.post().uri("/internal/catalogue/quotes").contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON).body(payload).retrieve().body(QuotePayload.class);
        } catch (RestClientException exception) {
            throw unavailable("CATALOGUE_UNAVAILABLE", "Could not verify current catalogue data");
        }
        if (quote == null || quote.dishes() == null || quote.missingDishIds() == null || quote.unknownExcludedAllergens() == null) {
            throw unavailable("CATALOGUE_UNAVAILABLE", "Catalogue returned an incomplete quote");
        }
        return quote;
    }

    private static void verifyDishFact(DishPayload dish) {
        if (dish == null || dish.dishId() == null || dish.name() == null || dish.vegType() == null
                || !DISH_TYPES.contains(dish.vegType()) || dish.jainFriendly() == null || dish.allergenCodes() == null
                || dish.allergenCodes().stream().anyMatch(code -> code == null || code.isBlank())
                || dish.pricePaise() == null || dish.pricePaise() < 0 || dish.prepMinutes() == null || dish.prepMinutes() < 0
                || dish.restaurant() == null) {
            throw unavailable("CATALOGUE_UNAVAILABLE", "Catalogue returned incomplete dish data");
        }
        RestaurantPayload restaurant = dish.restaurant();
        if (restaurant.restaurantId() == null || restaurant.name() == null || restaurant.city() == null
                || restaurant.open() == null) {
            throw unavailable("CATALOGUE_UNAVAILABLE", "Catalogue returned incomplete restaurant data");
        }
    }

    private static void checkEligibility(DishPayload dish, Profile profile, Set<String> excluded) {
        RestaurantPayload restaurant = dish.restaurant();
        if (!normalize(restaurant.city()).equals(normalize(profile.city()))) {
            throw new OrderingException(409, "RESTAURANT_CITY_MISMATCH", "The restaurant is outside the user's delivery city");
        }
        if (!restaurant.open()) {
            throw new OrderingException(409, "RESTAURANT_CLOSED", "This restaurant is closed");
        }
        if (dish.allergenCodes().stream().map(OrderingPolicy::normalize).anyMatch(excluded::contains)) {
            throw new OrderingException(409, "ALLERGEN_CONFLICT", "A dish contains an excluded allergen");
        }
        boolean allowed = switch (profile.diet()) {
            case "veg" -> dish.vegType().equals("veg");
            case "jain" -> dish.vegType().equals("veg") && dish.jainFriendly();
            case "eggetarian" -> dish.vegType().equals("veg") || dish.vegType().equals("egg");
            case "nonveg" -> true;
            default -> false;
        };
        if (!allowed) {
            throw new OrderingException(409, "DIET_CONFLICT", "A dish does not match the user's diet");
        }
    }

    private static void checkLimits(Cart cart, Profile profile, boolean checkout, long total, Integer eta) {
        long budget = cart.budgetCapPaise() == null ? profile.budgetPaise()
                : Math.min(cart.budgetCapPaise(), profile.budgetPaise());
        if (total > budget) {
            throw new OrderingException(409, "BUDGET_EXCEEDED", "The full cart total exceeds the applicable budget");
        }
        if (eta == null && (checkout || cart.maxEtaMinutes() != null)) {
            throw new OrderingException(409, "DELIVERY_LOCATION_REQUIRED", "Set delivery coordinates to verify the ETA");
        }
        if (cart.maxEtaMinutes() != null && eta > cart.maxEtaMinutes()) {
            throw new OrderingException(409, "ETA_EXCEEDED", "The estimated delivery time exceeds the cart limit");
        }
    }

    private static DeliveryLocation deliveryLocation(Profile profile) {
        if (profile.lat() != null) {
            return new DeliveryLocation(profile.lat(), profile.lng());
        }
        return profile.evaluator() ? EVAL_LOCATIONS.get(normalize(profile.city())) : null;
    }

    private static PricedCart emptyCart(DeliveryLocation location) {
        return new PricedCart(null, null, 0, null,
                location == null ? null : location.lat(), location == null ? null : location.lng(), List.of());
    }

    private static long addLineTotal(long total, long price, int quantity) {
        try {
            return Math.addExact(total, Math.multiplyExact(price, quantity));
        } catch (ArithmeticException exception) {
            throw new OrderingException(409, "CART_TOTAL_TOO_LARGE", "The full cart total cannot be represented");
        }
    }

    private static Integer deliveryEta(DeliveryLocation location, RestaurantPayload restaurant, int prep) {
        if (location == null) {
            return null;
        }
        Integer travelMinutes = restaurant.travelMinutes();
        if (travelMinutes == null || travelMinutes < 0 || travelMinutes > Integer.MAX_VALUE - prep) {
            throw unavailable("CATALOGUE_UNAVAILABLE", "Catalogue returned an invalid travel time");
        }
        return travelMinutes + prep;
    }

    private static String normalize(String value) {
        return value.strip().toLowerCase(Locale.ROOT);
    }

    private static OrderingException unavailable(String code, String message) {
        return new OrderingException(503, code, message);
    }

    private record DeliveryLocation(BigDecimal lat, BigDecimal lng) {
        DeliveryLocation(String lat, String lng) {
            this(new BigDecimal(lat), new BigDecimal(lng));
        }
    }

    private record ProfilePayload(UUID userId, String diet, Set<String> allergens, String city, BigDecimal budget,
                                  String addressText, BigDecimal lat, BigDecimal lng, Long profileRevision,
                                  Instant updatedAt, Boolean evaluator) {
    }

    private record QuoteRequest(Set<String> dishIds, Set<String> excludeAllergens, BigDecimal lat, BigDecimal lng) {
    }

    private record QuotePayload(List<DishPayload> dishes, Set<String> missingDishIds, Set<String> unknownExcludedAllergens) {
    }

    private record DishPayload(String dishId, String name, String vegType, Boolean jainFriendly, Set<String> allergenCodes,
                               Long pricePaise, Integer prepMinutes, RestaurantPayload restaurant) {
    }

    private record RestaurantPayload(String restaurantId, String name, String city, Boolean open, BigDecimal lat,
                                     BigDecimal lng, Integer travelMinutes) {
    }
}
