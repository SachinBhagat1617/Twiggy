package com.twiggy.catalogueService.dto;

import java.math.BigDecimal;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class DishInput {

    private String id;

    @JsonProperty("restaurant_id")
    private String restaurantId;

    private String name;

    @JsonProperty("veg_type")
    private String vegType;

    @JsonProperty("jain_friendly")
    private Boolean jainFriendly;

    @JsonProperty("spice_level")
    private Integer spiceLevel;

    private List<String> allergens;
    private BigDecimal price;

    @JsonProperty("prep_minutes")
    private Integer prepMinutes;

    private BigDecimal rating;
}
