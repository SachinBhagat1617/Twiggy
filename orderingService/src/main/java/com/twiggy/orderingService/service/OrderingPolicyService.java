package com.twiggy.orderingService.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import com.twiggy.orderingService.model.Cart;
import com.twiggy.orderingService.model.GroupCart;
import com.twiggy.orderingService.model.GroupCartItem;
import com.twiggy.orderingService.model.GroupMemberPolicy;
import com.twiggy.orderingService.model.OrderItem;
import com.twiggy.orderingService.model.PricedCart;
import com.twiggy.orderingService.model.Profile;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.codec.CodecException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

@Service
public class OrderingPolicyService {

    private static final String ORDERING_KEY_HEADER = "X-Twiggy-Ordering-Key";
    private static final Duration UPSTREAM_TIMEOUT = Duration.ofSeconds(4);
    private static final String USER_FAILURE = "Could not verify the current user profile";
    private static final String CATALOGUE_FAILURE = "Could not verify current catalogue data";

    private static final Set<String> DIETS = Set.of("veg", "jain", "eggetarian", "nonveg");
    private static final Set<String> DISH_TYPES = Set.of("veg", "egg", "nonveg");

    private final WebClient user;
    private final WebClient catalogue;
    private final String upstreamKey;

    public OrderingPolicyService(@Qualifier("orderingWebClientBuilder") WebClient.Builder client,
                                 @Value("${twiggy.ordering.user-url:http://localhost:8082}") String userUrl,
                                 @Value("${twiggy.ordering.catalogue-url:http://localhost:8081}") String catalogueUrl,
                                 @Value("${twiggy.ordering.upstream-key}") String upstreamKey) {
        user = client.clone().baseUrl(userUrl).build();
        catalogue = client.clone().baseUrl(catalogueUrl).build();
        this.upstreamKey = validateUpstreamKey(upstreamKey);
    }

    private static String validateUpstreamKey(String key) {
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(key);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("TWIGGY_ORDERING_UPSTREAM_KEY must be canonical Base64 for 32 bytes");
        }
        if (decoded.length != 32 || !Base64.getEncoder().encodeToString(decoded).equals(key)) {
            throw new IllegalArgumentException("TWIGGY_ORDERING_UPSTREAM_KEY must be canonical Base64 for 32 bytes");
        }
        return key;
    }

    public Profile fetchProfile(UUID userId, String bearerToken) {
        ProfilePayload payload;
        try {
            payload = user.get().uri("/internal/profiles/me")
                    .header(ORDERING_KEY_HEADER, upstreamKey)
                    .headers(headers -> headers.setBearerAuth(bearerToken))
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve().bodyToMono(ProfilePayload.class)
                    .timeout(UPSTREAM_TIMEOUT)
                    .onErrorMap(TimeoutException.class, error -> unavailable("USER_UNAVAILABLE", USER_FAILURE))
                    .block();
        } catch (WebClientResponseException exception) {
            int status = exception.getStatusCode().value();
            if (status == 401 || status == 404) {
                throw new OrderingException(401, "ACCOUNT_UNAVAILABLE", "User account is unavailable");
            }
            throw unavailable("USER_UNAVAILABLE", USER_FAILURE);
        } catch (WebClientException | CodecException exception) {
            throw unavailable("USER_UNAVAILABLE", USER_FAILURE);
        }

        if (payload == null || !userId.equals(payload.getUserId()) || payload.getProfileRevision() == null
                || payload.getProfileRevision() < 0 || payload.getDiet() == null || !DIETS.contains(payload.getDiet())
                || payload.getCity() == null || payload.getCity().isBlank() || payload.getBudget() == null
                || payload.getBudget().signum() < 0 || payload.getAllergens() == null
                || payload.getAllergens().stream().anyMatch(code -> code == null || code.isBlank())
                || (payload.getLat() == null) != (payload.getLng() == null)) {
            throw unavailable("USER_UNAVAILABLE", "User profile data is incomplete");
        }
        try {
            return new Profile(payload.getProfileRevision(), payload.getCity(), payload.getAddressText(),
                    payload.getLat(), payload.getLng(), payload.getDiet(), Set.copyOf(payload.getAllergens()),
                    payload.getBudget().movePointRight(2).longValueExact(), Boolean.FALSE.equals(payload.getEvaluator()));
        } catch (ArithmeticException exception) {
            throw unavailable("USER_UNAVAILABLE", "User profile budget is invalid");
        }
    }

    public PricedCart evaluate(Cart cart, Profile profile, boolean checkout, boolean enforce) {
        return evaluate(cart, profile, checkout, enforce, false);
    }

    public PricedCart evaluate(Cart cart, Profile profile, boolean checkout, boolean enforce, boolean allowOverBudget) {
        DeliveryLocation location = profile.getLat() == null ? null : new DeliveryLocation(profile.getLat(), profile.getLng());
        Map<String, Integer> items = cart.getItems();
        Set<String> cartExclusions = enforce ? cart.getExcludeAllergens() : Set.of();
        Set<String> excluded = normalizedAllergens(profile.getAllergens());
        cartExclusions.forEach(code -> excluded.add(normalizeAllergen(code)));
        PricedCart pricing = price(cart.getRestaurantId(), items, cartExclusions, location, dish -> {
            if (enforce) {
                checkRestaurant(dish.getRestaurant(), profile.getCity());
                checkDietAndAllergens(dish, profile.getDiet(), excluded);
            }
        });
        if (enforce && !items.isEmpty()) {
            Long budget = cart.getBudgetCapPaise();
            if (!allowOverBudget) {
                budget = budget == null ? profile.getBudgetPaise() : Math.min(budget, profile.getBudgetPaise());
            }
            checkLimits(budget, cart.getMaxEtaMinutes(), checkout, pricing);
        }
        return pricing;
    }

    public void requireGroupRestaurant(String restaurantId, String city) {
        RestaurantPayload restaurant;
        try {
            restaurant = catalogue.get().uri("/internal/catalogue/restaurants/{id}", restaurantId)
                    .header(ORDERING_KEY_HEADER, upstreamKey).accept(MediaType.APPLICATION_JSON)
                    .retrieve().bodyToMono(RestaurantPayload.class).timeout(UPSTREAM_TIMEOUT)
                    .onErrorMap(TimeoutException.class, error -> unavailable("CATALOGUE_UNAVAILABLE", CATALOGUE_FAILURE))
                    .block();
        } catch (WebClientResponseException.NotFound exception) {
            throw new OrderingException(404, "RESTAURANT_NOT_FOUND", "Restaurant does not exist");
        } catch (WebClientException | CodecException exception) {
            throw unavailable("CATALOGUE_UNAVAILABLE", CATALOGUE_FAILURE);
        }
        if (restaurant == null || !restaurantId.equals(restaurant.getRestaurantId())
                || restaurant.getCity() == null || restaurant.getOpen() == null) {
            throw unavailable("CATALOGUE_UNAVAILABLE", CATALOGUE_FAILURE);
        }
        checkRestaurant(restaurant, city);
    }

    public Map<UUID, GroupMemberPolicy> fetchGroupPolicies(UUID groupId, Set<UUID> memberIds, String bearerToken) {
        GroupMemberPolicy[] response;
        try {
            response = user.post().uri("/internal/profiles/group-policies")
                    .header(ORDERING_KEY_HEADER, upstreamKey)
                    .headers(headers -> headers.setBearerAuth(bearerToken))
                    .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of("groupId", groupId, "memberUserIds", memberIds))
                    .retrieve().bodyToMono(GroupMemberPolicy[].class).timeout(UPSTREAM_TIMEOUT)
                    .onErrorMap(TimeoutException.class, error -> unavailable("USER_UNAVAILABLE", USER_FAILURE))
                    .block();
        } catch (WebClientResponseException.NotFound exception) {
            throw new OrderingException(409, "GROUP_PROFILE_UNAVAILABLE", "A contributor's profile is no longer available");
        } catch (WebClientResponseException.Unauthorized exception) {
            throw new OrderingException(401, "ACCOUNT_UNAVAILABLE", "User account is unavailable");
        } catch (WebClientException | CodecException exception) {
            throw unavailable("USER_UNAVAILABLE", USER_FAILURE);
        }
        if (response == null || response.length != memberIds.size()) {
            throw unavailable("USER_UNAVAILABLE", USER_FAILURE);
        }
        Map<UUID, GroupMemberPolicy> policies = new HashMap<>();
        for (GroupMemberPolicy member : response) {
            if (member == null || !memberIds.contains(member.getUserId()) || member.getDiet() == null
                    || !DIETS.contains(member.getDiet()) || member.getProfileRevision() == null
                    || member.getProfileRevision() < 0 || member.getAllergens() == null
                    || member.getAllergens().stream().anyMatch(code -> code == null || code.isBlank())
                    || policies.putIfAbsent(member.getUserId(), member) != null) {
                throw unavailable("USER_UNAVAILABLE", USER_FAILURE);
            }
        }
        return policies;
    }

    public PricedCart evaluateGroup(GroupCart group, Map<UUID, GroupMemberPolicy> policies, long budget, boolean enforce) {
        Map<String, Integer> quantities = new HashMap<>();
        Map<String, Set<UUID>> contributors = new HashMap<>();
        try {
            for (GroupCartItem item : group.getItems()) {
                quantities.merge(item.getDishId(), item.getQuantity(), Math::addExact);
                contributors.computeIfAbsent(item.getDishId(), ignored -> new HashSet<>()).add(item.getMemberUserId());
            }
        } catch (ArithmeticException exception) {
            throw new OrderingException(400, "INVALID_QUANTITY", "The combined quantity is too large");
        }
        Set<String> groupExclusions = enforce && !quantities.isEmpty()
                ? normalizedAllergens(requireGroupPolicy(policies.get(group.getHostUserId())).getAllergens())
                : Set.of();
        PricedCart pricing = price(group.getRestaurantId(), quantities, Set.of(),
                new DeliveryLocation(group.getLat(), group.getLng()), dish -> {
                    if (enforce) {
                        checkRestaurant(dish.getRestaurant(), group.getCity());
                        checkAllergens(dish, groupExclusions);
                        for (UUID memberId : contributors.get(dish.getDishId())) {
                            GroupMemberPolicy member = requireGroupPolicy(policies.get(memberId));
                            checkDietAndAllergens(dish, member.getDiet(), normalizedAllergens(member.getAllergens()));
                        }
                    }
                });
        if (enforce && !quantities.isEmpty()) {
            checkLimits(budget, group.getMaxEtaMinutes(), true, pricing);
        }
        return pricing;
    }

    private static GroupMemberPolicy requireGroupPolicy(GroupMemberPolicy member) {
        if (member == null) {
            throw unavailable("USER_UNAVAILABLE", USER_FAILURE);
        }
        return member;
    }

    private PricedCart price(String restaurantId, Map<String, Integer> items, Set<String> exclusions,
                             DeliveryLocation location, Consumer<DishPayload> validateDish) {
        if (items.isEmpty() && exclusions.isEmpty()) {
            return emptyCart(location);
        }
        QuotePayload quote = requestQuote(items.keySet(), exclusions, location);
        if (!quote.getUnknownExcludedAllergens().isEmpty()) {
            throw new OrderingException(400, "INVALID_ALLERGEN", "A cart exclusion is not a known allergen code");
        }
        if (!quote.getMissingDishIds().isEmpty()) {
            throw new OrderingException(404, "DISH_NOT_FOUND", "A cart dish is no longer in the catalogue");
        }
        if (items.isEmpty()) {
            return emptyCart(location);
        }

        Map<String, DishPayload> byId = new HashMap<>();
        for (DishPayload dish : quote.getDishes()) {
            verifyDishFact(dish);
            if (!items.containsKey(dish.getDishId()) || byId.put(dish.getDishId(), dish) != null) {
                throw unavailable("CATALOGUE_UNAVAILABLE", "Catalogue returned inconsistent cart dishes");
            }
        }
        if (byId.size() != items.size()) {
            throw unavailable("CATALOGUE_UNAVAILABLE", "Catalogue returned incomplete cart dishes");
        }

        RestaurantPayload restaurant = quote.getDishes().getFirst().getRestaurant();
        List<OrderItem> pricedItems = new ArrayList<>();
        int prep = 0;
        long total = 0;
        for (String dishId : items.keySet().stream().sorted().toList()) {
            DishPayload dish = byId.get(dishId);
            if (!restaurant.equals(dish.getRestaurant()) || (restaurantId != null
                    && !restaurantId.equals(restaurant.getRestaurantId()))) {
                throw new OrderingException(409, "CART_RESTAURANT_MISMATCH", "A cart can contain dishes from only one restaurant");
            }
            validateDish.accept(dish);
            int quantity = items.get(dishId);
            if (quantity <= 0) {
                throw new OrderingException(400, "INVALID_QUANTITY", "Cart quantity must be positive");
            }
            pricedItems.add(new OrderItem(dish.getDishId(), dish.getName(), quantity, dish.getPricePaise()));
            prep = Math.max(prep, dish.getPrepMinutes());
            total = addLineTotal(total, dish.getPricePaise(), quantity);
        }

        Integer eta = deliveryEta(location, restaurant, prep);
        return new PricedCart(restaurant.getRestaurantId(), restaurant.getName(), total, eta, prep,
                location == null ? null : location.getLat(), location == null ? null : location.getLng(), pricedItems);
    }

    private QuotePayload requestQuote(Set<String> dishIds, Set<String> exclusions, DeliveryLocation location) {
        var payload = new QuoteRequest(dishIds, exclusions,
                location == null ? null : location.getLat(), location == null ? null : location.getLng());
        QuotePayload quote;
        try {
            quote = catalogue.post().uri("/internal/catalogue/quotes")
                    .header(ORDERING_KEY_HEADER, upstreamKey).contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON).bodyValue(payload)
                    .retrieve().bodyToMono(QuotePayload.class)
                    .timeout(UPSTREAM_TIMEOUT)
                    .onErrorMap(TimeoutException.class, error -> unavailable("CATALOGUE_UNAVAILABLE", CATALOGUE_FAILURE))
                    .block();
        } catch (WebClientException | CodecException exception) {
            throw unavailable("CATALOGUE_UNAVAILABLE", CATALOGUE_FAILURE);
        }
        if (quote == null || quote.getDishes() == null || quote.getMissingDishIds() == null
                || quote.getUnknownExcludedAllergens() == null) {
            throw unavailable("CATALOGUE_UNAVAILABLE", "Catalogue returned an incomplete quote");
        }
        return quote;
    }

    private static void verifyDishFact(DishPayload dish) {
        if (dish == null || dish.getDishId() == null || dish.getName() == null || dish.getVegType() == null
                || !DISH_TYPES.contains(dish.getVegType()) || dish.getJainFriendly() == null || dish.getAllergenCodes() == null
                || dish.getAllergenCodes().stream().anyMatch(code -> code == null || code.isBlank())
                || dish.getPricePaise() == null || dish.getPricePaise() < 0 || dish.getPrepMinutes() == null
                || dish.getPrepMinutes() < 0 || dish.getRestaurant() == null) {
            throw unavailable("CATALOGUE_UNAVAILABLE", "Catalogue returned incomplete dish data");
        }
        RestaurantPayload restaurant = dish.getRestaurant();
        if (restaurant.getRestaurantId() == null || restaurant.getName() == null || restaurant.getCity() == null
                || restaurant.getOpen() == null) {
            throw unavailable("CATALOGUE_UNAVAILABLE", "Catalogue returned incomplete restaurant data");
        }
    }

    private static void checkRestaurant(RestaurantPayload restaurant, String city) {
        if (!normalize(restaurant.getCity()).equals(normalize(city))) {
            throw new OrderingException(409, "RESTAURANT_CITY_MISMATCH", "The restaurant is outside the user's delivery city");
        }
        if (!restaurant.getOpen()) {
            throw new OrderingException(409, "RESTAURANT_CLOSED", "This restaurant is closed");
        }
    }

    private static void checkDietAndAllergens(DishPayload dish, String diet, Set<String> excluded) {
        checkAllergens(dish, excluded);
        boolean allowed = switch (diet) {
            case "veg" -> dish.getVegType().equals("veg");
            case "jain" -> dish.getVegType().equals("veg") && dish.getJainFriendly();
            case "eggetarian" -> dish.getVegType().equals("veg") || dish.getVegType().equals("egg");
            case "nonveg" -> true;
            default -> false;
        };
        if (!allowed) {
            throw new OrderingException(409, "DIET_CONFLICT", "A dish does not match the user's diet");
        }
    }

    private static void checkAllergens(DishPayload dish, Set<String> excluded) {
        if (dish.getAllergenCodes().stream().map(OrderingPolicyService::normalizeAllergen).anyMatch(excluded::contains)) {
            throw new OrderingException(409, "ALLERGEN_CONFLICT", "A dish contains an excluded allergen");
        }
    }

    private static void checkLimits(Long budget, Integer maxEtaMinutes, boolean checkout, PricedCart pricing) {
        if (budget != null && pricing.getTotalPaise() > budget) {
            throw new OrderingException(409, "BUDGET_EXCEEDED", "The full cart total exceeds the applicable budget");
        }
        Integer eta = pricing.getEtaMinutes();
        if (eta == null && (checkout || maxEtaMinutes != null)) {
            throw new OrderingException(409, "DELIVERY_LOCATION_REQUIRED", "Set delivery coordinates to verify the ETA");
        }
        if (maxEtaMinutes != null && eta > maxEtaMinutes) {
            throw new OrderingException(409, "ETA_EXCEEDED", "The estimated delivery time exceeds the cart limit");
        }
    }

    private static PricedCart emptyCart(DeliveryLocation location) {
        return new PricedCart(null, null, 0, null, 0,
                location == null ? null : location.getLat(), location == null ? null : location.getLng(), List.of());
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
        Integer travelMinutes = restaurant.getTravelMinutes();
        if (travelMinutes == null || travelMinutes < 0 || travelMinutes > Integer.MAX_VALUE - prep) {
            throw unavailable("CATALOGUE_UNAVAILABLE", "Catalogue returned an invalid travel time");
        }
        return travelMinutes + prep;
    }

    private static String normalize(String value) {
        return value.strip().toLowerCase(Locale.ROOT);
    }

    private static Set<String> normalizedAllergens(Set<String> allergens) {
        Set<String> result = new HashSet<>();
        allergens.forEach(code -> result.add(normalizeAllergen(code)));
        return result;
    }

    private static String normalizeAllergen(String code) {
        String normalized = normalize(code);
        return switch (normalized) {
            case "peanuts" -> "peanut";
            case "tree nut", "tree nuts", "tree-nut", "tree-nuts", "tree_nuts" -> "tree_nut";
            default -> normalized;
        };
    }

    private static OrderingException unavailable(String code, String message) {
        return new OrderingException(503, code, message);
    }

    @Getter
    @RequiredArgsConstructor
    private static final class DeliveryLocation {
        private final BigDecimal lat;
        private final BigDecimal lng;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    private static final class ProfilePayload {
        private UUID userId;
        private String diet;
        private Set<String> allergens;
        private String city;
        private BigDecimal budget;
        private String addressText;
        private BigDecimal lat;
        private BigDecimal lng;
        private Long profileRevision;
        private Instant updatedAt;
        private Boolean evaluator;
    }

    @Getter
    @RequiredArgsConstructor
    private static final class QuoteRequest {
        private final Set<String> dishIds;
        private final Set<String> excludeAllergens;
        private final BigDecimal lat;
        private final BigDecimal lng;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    private static final class QuotePayload {
        private List<DishPayload> dishes;
        private Set<String> missingDishIds;
        private Set<String> unknownExcludedAllergens;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    private static final class DishPayload {
        private String dishId;
        private String name;
        private String vegType;
        private Boolean jainFriendly;
        private Set<String> allergenCodes;
        private Long pricePaise;
        private Integer prepMinutes;
        private RestaurantPayload restaurant;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @EqualsAndHashCode
    private static final class RestaurantPayload {
        private String restaurantId;
        private String name;
        private String city;
        private Boolean open;
        private BigDecimal lat;
        private BigDecimal lng;
        private Integer travelMinutes;
    }
}
