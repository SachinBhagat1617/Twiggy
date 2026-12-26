package com.twiggy.userService.dto;

import java.math.BigDecimal;
import java.util.List;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class ProfileRequest {

    @NotBlank
    @Pattern(regexp = "veg|jain|eggetarian|nonveg")
    private String diet;

    @NotNull
    private List<@NotBlank @Size(max = 32) String> allergens;

    @NotBlank
    @Size(max = 120)
    private String city;

    @NotNull
    @DecimalMin("0")
    private BigDecimal budget;

    @Size(max = 500)
    private String addressText;

    @Digits(integer = 3, fraction = 6)
    @DecimalMin("-90")
    @DecimalMax("90")
    private BigDecimal lat;

    @Digits(integer = 3, fraction = 6)
    @DecimalMin("-180")
    @DecimalMax("180")
    private BigDecimal lng;
}

