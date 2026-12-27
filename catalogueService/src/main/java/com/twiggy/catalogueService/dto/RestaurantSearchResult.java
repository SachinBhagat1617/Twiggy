package com.twiggy.catalogueService.dto;

import java.math.BigDecimal;
import java.util.List;

import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class RestaurantSearchResult {

    private final String restaurantId;
    private final String restaurantName;
    private final String city;
    private final String cuisine;
    private final BigDecimal rating;
    private final List<DishMatch> matchingDishes;

    @Getter
    @Builder
    public static class DishMatch {

        private final String dishId;
        private final String name;
        private final String vegType;
        private final boolean jainFriendly;
        private final BigDecimal price;
        private final short spiceLevel;
        private final short prepMinutes;
        private final Integer etaMinutes;
        private final List<String> allergenCodes;
    }
}
