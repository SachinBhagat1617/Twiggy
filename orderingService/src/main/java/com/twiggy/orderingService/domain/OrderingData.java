package com.twiggy.orderingService.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class OrderingData {
    private OrderingData() {}

    public record Cart(UUID id, UUID userId, String restaurantId, long revision, Long budgetCapPaise,
                       Integer maxEtaMinutes, Set<String> excludeAllergens, Map<String, Integer> items) {
        public Cart {
            excludeAllergens = Set.copyOf(excludeAllergens);
            items = Map.copyOf(items);
        }
    }

    public record QuotedLine(int quantity, long unitPricePaise) {}

    public record Confirmation(UUID id, UUID cartId, UUID userId, long cartRevision, long profileRevision,
                               long totalPaise, int etaMinutes, Instant expiresAt, boolean secondApproval,
                               String state, Map<String, QuotedLine> lines) {
        public Confirmation {
            lines = Map.copyOf(lines);
        }
    }

    public record Line(String dishId, String name, int quantity, long unitPricePaise) {}

    public record Order(UUID id, UUID userId, UUID cartId, long cartRevision, UUID confirmationId,
                        String restaurantId, String restaurantName, String city, String addressText,
                        BigDecimal lat, BigDecimal lng, long totalPaise, int etaMinutes,
                        Instant placedAt, Instant cancelledAt, List<Line> items) {
        public Order {
            items = List.copyOf(items);
        }
    }

    public record Profile(long revision, String city, String addressText, BigDecimal lat, BigDecimal lng,
                          String diet, Set<String> allergens, long budgetPaise, boolean evaluator) {
        public Profile {
            allergens = Set.copyOf(allergens);
        }
    }

    public record PricedCart(String restaurantId, String restaurantName, long totalPaise, Integer etaMinutes,
                            BigDecimal lat, BigDecimal lng, List<Line> items) {
        public PricedCart {
            items = List.copyOf(items);
        }
    }
}
