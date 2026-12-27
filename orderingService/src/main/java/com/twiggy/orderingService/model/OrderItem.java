package com.twiggy.orderingService.model;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Embeddable
@Getter
@AllArgsConstructor
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrderItem {
    @Column(name = "dish_id", length = 32, nullable = false)
    private String dishId;

    @Column(name = "dish_name", length = 120, nullable = false)
    private String name;

    @Column(nullable = false)
    private int quantity;

    @Column(name = "unit_price_paise", nullable = false)
    private long unitPricePaise;

    boolean matchesQuote(OrderItem other) {
        return dishId.equals(other.dishId)
                && quantity == other.quantity
                && unitPricePaise == other.unitPricePaise;
    }
}
