package com.twiggy.catalogueService.dto;

import java.math.BigDecimal;
import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
@AllArgsConstructor
public class MenuResponse {

    private final String restaurantId;
    private final String restaurantName;
    private final boolean open;
    private final String openHours;
    private final List<DishItem> dishes;

    @Getter
    @Builder
    @AllArgsConstructor
    public static class DishItem {

        private final String dishId;
        private final String name;
        private final String vegType;
        private final boolean jainFriendly;
        private final short spiceLevel;
        private final BigDecimal price;
        private final short prepMinutes;
        private final BigDecimal rating;
        private final List<String> allergenCodes;
    }
}
