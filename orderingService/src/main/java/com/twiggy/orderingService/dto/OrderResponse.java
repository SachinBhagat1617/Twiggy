package com.twiggy.orderingService.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.twiggy.orderingService.model.Order;
import com.twiggy.orderingService.service.CheckoutService.TrackedOrder;
import com.twiggy.orderingService.service.OrderTimeline.Status;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public final class OrderResponse {
    private final UUID orderId;
    private final Status status;
    private final String restaurantId;
    private final String restaurantName;
    private final List<LineItemResponse> items;
    private final BigDecimal total;
    private final String currency;
    private final Delivery delivery;
    private final Instant placedAt;
    private final Instant cancelledAt;
    private final UUID groupCartId;
    private final boolean demoAdvanceAvailable;

    @Getter
    @AllArgsConstructor
    public static final class Delivery {
        private final String city;
        private final String addressText;
        private final BigDecimal lat;
        private final BigDecimal lng;
        private final int etaMinutes;
        private final Instant estimatedDeliveryAt;
        private final Long remainingEtaMinutes;
    }

    public static OrderResponse from(TrackedOrder result) {
        Order order = result.getOrder();
        Delivery delivery = new Delivery(order.getCity(), order.getAddressText(), order.getLat(), order.getLng(),
                order.getEtaMinutes(), result.getEstimatedDeliveryAt(), result.getRemainingEtaMinutes());
        return new OrderResponse(order.getId(), result.getStatus(), order.getRestaurantId(), order.getRestaurantName(),
                order.getItems().stream().map(LineItemResponse::from).toList(), BigDecimal.valueOf(order.getTotalPaise(), 2),
                "INR", delivery, order.getPlacedAt(), order.getCancelledAt(), order.getGroupCartId(), result.isDemoAdvanceAvailable());
    }
}
