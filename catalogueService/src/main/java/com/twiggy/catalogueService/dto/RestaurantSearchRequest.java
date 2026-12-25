package com.twiggy.catalogueService.dto;

import java.math.BigDecimal;
import java.util.List;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class RestaurantSearchRequest {

    private String city;
    private String cuisine;

    @DecimalMin("0")
    private BigDecimal maxPrice;

    @DecimalMin("0")
    @DecimalMax("5")
    private BigDecimal minRestaurantRating;

    @Min(0)
    @Max(5)
    private Short minSpice;

    @Pattern(regexp = "veg|egg|nonveg")
    private String vegType;

    @Pattern(regexp = "veg|jain|eggetarian|nonveg")
    private String diet;

    private List<@NotBlank @Size(max = 32) String> excludeAllergens = List.of();

    @DecimalMin("-90")
    @DecimalMax("90")
    private BigDecimal lat;

    @DecimalMin("-180")
    @DecimalMax("180")
    private BigDecimal lng;

    @Min(0)
    private Integer maxEtaMinutes;

    @AssertTrue(message = "Provide both lat and lng when supplying a location or an ETA limit")
    public boolean isDeliveryLocationValid() {
        return (lat != null && lng != null)
                || (lat == null && lng == null && maxEtaMinutes == null);
    }
}
