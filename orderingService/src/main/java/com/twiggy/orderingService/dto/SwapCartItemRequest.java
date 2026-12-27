package com.twiggy.orderingService.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class SwapCartItemRequest {
    @NotBlank
    @Size(max = 32)
    private String dishId;

    @NotBlank
    @Size(max = 32)
    private String replacementDishId;
}
