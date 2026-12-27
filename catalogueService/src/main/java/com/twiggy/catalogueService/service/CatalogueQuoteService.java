package com.twiggy.catalogueService.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.twiggy.catalogueService.dto.CatalogueQuote;
import com.twiggy.catalogueService.dto.CatalogueQuote.DishQuote;
import com.twiggy.catalogueService.dto.CatalogueQuote.RestaurantQuote;
import com.twiggy.catalogueService.model.Allergen;
import com.twiggy.catalogueService.model.Dish;
import com.twiggy.catalogueService.model.Restaurant;
import com.twiggy.catalogueService.repository.AllergenRepository;
import com.twiggy.catalogueService.repository.DishRepository;
import com.twiggy.catalogueService.repository.RestaurantRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CatalogueQuoteService {

    private final DishRepository dishes;
    private final RestaurantRepository restaurants;
    private final AllergenRepository allergens;
    private final DeliveryEstimator estimator;

    public CatalogueQuoteService(DishRepository dishes, RestaurantRepository restaurants,
                                 AllergenRepository allergens, DeliveryEstimator estimator) {
        this.dishes = dishes;
        this.restaurants = restaurants;
        this.allergens = allergens;
        this.estimator = estimator;
    }

    public Optional<RestaurantQuote> restaurant(String restaurantId) {
        return restaurants.findById(restaurantId).map(restaurant -> new RestaurantQuote(
                restaurant.getId(), restaurant.getName(), restaurant.getCity(), restaurant.isOpen(),
                restaurant.getLatitude(), restaurant.getLongitude(), null));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CatalogueQuote quote(CatalogueQuote.Request request) {
        Set<String> unknownAllergens = new HashSet<>(request.excludeAllergens());
        if (!unknownAllergens.isEmpty()) {
            for (Allergen allergen : allergens.findAllById(unknownAllergens)) {
                unknownAllergens.remove(allergen.getCode());
            }
        }
        if (request.dishIds().isEmpty()) {
            return new CatalogueQuote(List.of(), Set.of(), unknownAllergens);
        }

        List<Dish> matchingDishes = dishes.findByIdIn(request.dishIds());
        Set<String> restaurantIds = new HashSet<>();
        for (Dish dish : matchingDishes) {
            restaurantIds.add(dish.getRestaurantId());
        }
        Map<String, RestaurantQuote> restaurantQuotes = new HashMap<>();
        for (Restaurant restaurant : restaurants.findAllById(restaurantIds)) {
            restaurantQuotes.put(restaurant.getId(), new RestaurantQuote(restaurant.getId(), restaurant.getName(),
                    restaurant.getCity(), restaurant.isOpen(), restaurant.getLatitude(), restaurant.getLongitude(),
                    estimator.travelMinutes(request.lat(), request.lng(), restaurant)));
        }

        Set<String> missingDishes = new HashSet<>(request.dishIds());
        List<DishQuote> quotedDishes = new ArrayList<>();
        for (Dish dish : matchingDishes) {
            RestaurantQuote restaurant = restaurantQuotes.get(dish.getRestaurantId());
            if (restaurant != null) {
                quotedDishes.add(new DishQuote(dish.getId(), dish.getName(), dish.getVegType(), dish.isJainFriendly(),
                        Set.copyOf(dish.getAllergenCodes()), dish.getPricePaise(), dish.getPrepMinutes(), restaurant));
                missingDishes.remove(dish.getId());
            }
        }
        return new CatalogueQuote(quotedDishes, missingDishes, unknownAllergens);
    }
}
