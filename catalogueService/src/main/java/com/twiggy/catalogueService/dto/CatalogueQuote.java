package com.twiggy.catalogueService.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CatalogueQuote(
        List<DishQuote> dishes, Set<String> missingDishIds, Set<String> unknownExcludedAllergens) {

    public record Request(
            @NotNull @Size(max = 100) Set<@NotBlank @Size(max = 32) String> dishIds,
            @NotNull @Size(max = 100) Set<@NotBlank @Size(max = 32) String> excludeAllergens,
            @DecimalMin("-90") @DecimalMax("90") BigDecimal lat,
            @DecimalMin("-180") @DecimalMax("180") BigDecimal lng) {
    }

    public record DishQuote(String dishId, String name, String vegType, boolean jainFriendly,
                            Set<String> allergenCodes, long pricePaise, int prepMinutes, RestaurantQuote restaurant) {
    }

    public record RestaurantQuote(String restaurantId, String name, String city, boolean open,
                                  BigDecimal lat, BigDecimal lng, Integer travelMinutes) {
    }
}
