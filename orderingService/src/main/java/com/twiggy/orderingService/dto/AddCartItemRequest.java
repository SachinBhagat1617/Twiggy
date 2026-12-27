package com.twiggy.orderingService.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class AddCartItemRequest {
    @NotBlank
    @Size(max = 32)
    private String dishId;

    @NotNull
    @Positive
    private Integer quantity;

    @Valid
    private CartConstraintsRequest constraints;

    private boolean allowOverBudget;
}
