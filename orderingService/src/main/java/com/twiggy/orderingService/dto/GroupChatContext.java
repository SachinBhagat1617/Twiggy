package com.twiggy.orderingService.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public final class GroupChatContext {
    private final UUID hostUserId;
    private final String restaurantId;
    private final String deliveryCity;
    private final BigDecimal deliveryLat;
    private final BigDecimal deliveryLng;
    private final BigDecimal budgetCap;
    private final Integer maxEtaMinutes;
    private final BigDecimal total;
    private final String status;
    private final List<Member> members;

    @Getter
    @AllArgsConstructor
    public static final class Member {
        private final UUID userId;
        private final String displayName;
        private final String diet;
        private final Set<String> allergens;
    }
}
