package com.twiggy.orderingService.dto;

import java.time.Instant;
import java.util.List;

import com.twiggy.orderingService.model.Order;

public record RecentOrderResponse(String restaurantId, String restaurantName, Instant placedAt, List<Item> items) {
    public record Item(String dishId, String name) {}

    public static RecentOrderResponse from(Order order) {
        return new RecentOrderResponse(order.getRestaurantId(), order.getRestaurantName(), order.getPlacedAt(),
                order.getItems().stream().map(item -> new Item(item.getDishId(), item.getName())).toList());
    }
}
