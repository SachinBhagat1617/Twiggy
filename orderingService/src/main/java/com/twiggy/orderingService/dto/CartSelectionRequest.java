package com.twiggy.orderingService.dto;

import java.util.List;
import java.util.UUID;

import com.twiggy.orderingService.service.CartService.Selection;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class CartSelectionRequest {
    @NotNull
    private UUID expectedCartId;

    @NotNull
    @PositiveOrZero
    private Long expectedRevision;

    @NotBlank
    @Size(max = 32)
    private String restaurantId;

    @NotNull
    @Size(min = 1, max = 12)
    private List<@NotBlank @Size(max = 32) String> dishIds;

    private boolean replace;

    @Valid
    private CartConstraintsRequest constraints;

    public Selection toSelection() {
        return new Selection(expectedCartId, expectedRevision, restaurantId, dishIds, replace,
                constraints == null ? null : constraints.toConstraints());
    }
}
