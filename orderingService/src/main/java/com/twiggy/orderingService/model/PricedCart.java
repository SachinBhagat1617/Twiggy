package com.twiggy.orderingService.model;

import java.math.BigDecimal;
import java.util.List;

import lombok.Getter;

@Getter
public final class PricedCart {
    private final String restaurantId;
    private final String restaurantName;
    private final long totalPaise;
    private final Integer etaMinutes;
    private final Integer prepMinutes;
    private final BigDecimal lat;
    private final BigDecimal lng;
    private final List<OrderItem> items;

    public PricedCart(String restaurantId, String restaurantName, long totalPaise, Integer etaMinutes, Integer prepMinutes,
                      BigDecimal lat, BigDecimal lng, List<OrderItem> items) {
        this.restaurantId = restaurantId;
        this.restaurantName = restaurantName;
        this.totalPaise = totalPaise;
        this.etaMinutes = etaMinutes;
        this.prepMinutes = prepMinutes;
        this.lat = lat;
        this.lng = lng;
        this.items = List.copyOf(items);
    }
}
