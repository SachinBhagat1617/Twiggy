package com.twiggy.catalogueService.dto;

import java.math.BigDecimal;

import com.fasterxml.jackson.annotation.JsonProperty;

import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class RestaurantInput {

    private String id;
    private String name;
    private String city;
    private String cuisine;
    private String description;
    private BigDecimal lat;
    private BigDecimal lng;
    private BigDecimal rating;

    @JsonProperty("open_hours")
    private String openHours;

    @JsonProperty("is_open")
    private Boolean open;

    @JsonProperty("price_band")
    private Integer priceBand;
}
