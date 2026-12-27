package com.twiggy.orderingService.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.twiggy.orderingService.service.CheckoutService.Preview;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public final class OrderPreviewResponse {
    private final CartResponse cart;
    private final UUID confirmationId;
    private final Instant expiresAt;
    private final boolean requiresReconfirmation;
    private final boolean overBudget;
    private final BigDecimal budget;

    public static OrderPreviewResponse from(Preview result) {
        return new OrderPreviewResponse(CartResponse.from(result.getCart()), result.getConfirmationId(),
                result.getExpiresAt(), result.isRequiresReconfirmation(), result.isOverBudget(),
                BigDecimal.valueOf(result.getBudgetPaise(), 2));
    }
}
