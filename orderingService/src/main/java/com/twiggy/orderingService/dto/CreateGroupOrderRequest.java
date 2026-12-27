package com.twiggy.orderingService.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class CreateGroupOrderRequest {
    @NotBlank
    @Size(max = 32)
    private String restaurantId;

    @DecimalMin("0")
    @Digits(integer = 16, fraction = 2)
    private BigDecimal budgetCap;

    @PositiveOrZero
    private Integer maxEtaMinutes;

    public Long budgetCapPaise() {
        return budgetCap == null ? null : budgetCap.movePointRight(2).longValueExact();
    }
}
