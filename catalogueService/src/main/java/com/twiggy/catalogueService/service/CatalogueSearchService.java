package com.twiggy.catalogueService.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.twiggy.catalogueService.dto.RestaurantSearchRequest;
import com.twiggy.catalogueService.dto.RestaurantSearchResult;
import com.twiggy.catalogueService.model.Dish;
import com.twiggy.catalogueService.model.Restaurant;
import com.twiggy.catalogueService.repository.AllergenRepository;
import com.twiggy.catalogueService.repository.DishRepository;
import com.twiggy.catalogueService.repository.RestaurantRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CatalogueSearchService {

    private static final double EARTH_RADIUS_KM = 6371.0;

    private final DishRepository dishRepository;
    private final RestaurantRepository restaurantRepository;
    private final AllergenRepository allergenRepository;
    private final double travelSpeedKmh;

    public CatalogueSearchService(
            DishRepository dishRepository,
            RestaurantRepository restaurantRepository,
            AllergenRepository allergenRepository,
            @Value("${twiggy.delivery.travel-speed-kmh:20}") double travelSpeedKmh) {
        if (!Double.isFinite(travelSpeedKmh) || travelSpeedKmh <= 0) {
            throw new IllegalArgumentException("Delivery travel speed must be positive");
        }
        this.dishRepository = dishRepository;
        this.restaurantRepository = restaurantRepository;
        this.allergenRepository = allergenRepository;
        this.travelSpeedKmh = travelSpeedKmh;
    }

    @Transactional(readOnly = true)
    public List<RestaurantSearchResult> search(RestaurantSearchRequest request) {
        Set<String> excluded = Set.copyOf(request.getExcludeAllergens());
        if (!excluded.isEmpty() && allergenRepository.findAllById(excluded).size() != excluded.size()) {
            throw new IllegalArgumentException("excludeAllergens contains an unknown allergen code");
        }

        List<Dish> candidates = dishRepository.findSearchCandidates(
                normalize(request.getCity()), normalize(request.getCuisine()),
                toPaise(request.getMaxPrice()), request.getMinRestaurantRating(),
                request.getMinSpice(), request.getVegType(), request.getDiet());

        Map<String, List<Dish>> byRestaurant = new LinkedHashMap<>();
        for (Dish dish : candidates) {
            List<Dish> restaurantDishes = byRestaurant.computeIfAbsent(
                    dish.getRestaurantId(), restaurantId -> new ArrayList<>());
            restaurantDishes.add(dish);
        }

        Map<String, Restaurant> restaurants = new HashMap<>();
        for (Restaurant restaurant : restaurantRepository.findAllById(byRestaurant.keySet())) {
            restaurants.put(restaurant.getId(), restaurant);
        }

        List<RestaurantSearchResult> results = new ArrayList<>();
        for (var entry : byRestaurant.entrySet()) {
            Restaurant restaurant = restaurants.get(entry.getKey());
            if (restaurant == null || !restaurant.isOpen()) {
                continue;
            }

            Integer travelMinutes = request.getLat() == null ? null : travelMinutes(request, restaurant);
            List<RestaurantSearchResult.DishMatch> matches =
                    matchingDishes(entry.getValue(), excluded, travelMinutes, request.getMaxEtaMinutes());

            if (!matches.isEmpty()) {
                results.add(RestaurantSearchResult.builder()
                        .restaurantId(restaurant.getId())
                        .restaurantName(restaurant.getName())
                        .city(restaurant.getCity())
                        .cuisine(restaurant.getCuisine())
                        .rating(restaurant.getRating())
                        .matchingDishes(matches)
                        .build());
            }
        }

        return results;
    }

    private List<RestaurantSearchResult.DishMatch> matchingDishes(
            List<Dish> dishes, Set<String> excluded, Integer travelMinutes, Integer maxEtaMinutes) {
        List<RestaurantSearchResult.DishMatch> matches = new ArrayList<>();

        for (Dish dish : dishes) {
            if (!Collections.disjoint(dish.getAllergenCodes(), excluded)) {
                continue;
            }

            Integer etaMinutes = travelMinutes == null
                    ? null : Math.addExact(travelMinutes, dish.getPrepMinutes());
            if (maxEtaMinutes != null && (etaMinutes == null || etaMinutes > maxEtaMinutes)) {
                continue;
            }

            matches.add(RestaurantSearchResult.DishMatch.builder()
                    .dishId(dish.getId())
                    .name(dish.getName())
                    .vegType(dish.getVegType())
                    .jainFriendly(dish.isJainFriendly())
                    .price(BigDecimal.valueOf(dish.getPricePaise(), 2))
                    .spiceLevel(dish.getSpiceLevel())
                    .prepMinutes(dish.getPrepMinutes())
                    .etaMinutes(etaMinutes)
                    .allergenCodes(dish.getAllergenCodes().stream().sorted().toList())
                    .build());
        }

        return matches;
    }

    private int travelMinutes(RestaurantSearchRequest request, Restaurant restaurant) {
        double fromLat = Math.toRadians(request.getLat().doubleValue());
        double toLat = Math.toRadians(restaurant.getLatitude().doubleValue());
        double latDelta = toLat - fromLat;
        double lngDelta = Math.toRadians(
                restaurant.getLongitude().doubleValue() - request.getLng().doubleValue());

        double a = Math.pow(Math.sin(latDelta / 2), 2)
                + Math.cos(fromLat) * Math.cos(toLat) * Math.pow(Math.sin(lngDelta / 2), 2);
        double distanceKm = 2 * EARTH_RADIUS_KM * Math.asin(Math.sqrt(Math.min(1, a)));
        return (int) Math.ceil(distanceKm * 60 / travelSpeedKmh);
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value.strip().toLowerCase(Locale.ROOT);
    }

    private static Long toPaise(BigDecimal price) {
        if (price == null) {
            return null;
        }
        try {
            return price.movePointRight(2).longValueExact();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("maxPrice must be representable as whole paise", exception);
        }
    }
}
