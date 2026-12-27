package com.twiggy.orderingService.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.twiggy.orderingService.model.Confirmation;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ReconfirmationResponse {
    private final String code;
    private final String message;
    private final UUID confirmationId;
    private final Instant expiresAt;
    private final BigDecimal total;
    private final BigDecimal budget;
    private final Boolean overBudget;

    public static ReconfirmationResponse from(Confirmation confirmation, Long personalBudgetPaise) {
        BigDecimal total = personalBudgetPaise == null ? null : BigDecimal.valueOf(confirmation.getTotalPaise(), 2);
        BigDecimal budget = personalBudgetPaise == null ? null : BigDecimal.valueOf(personalBudgetPaise, 2);
        Boolean overBudget = budget == null ? null : total.compareTo(budget) > 0;
        return new ReconfirmationResponse("RECONFIRM_REQUIRED", "Orders above ₹2,000 require a second approval",
                confirmation.getId(), confirmation.getExpiresAt(), total, budget, overBudget);
    }
}
