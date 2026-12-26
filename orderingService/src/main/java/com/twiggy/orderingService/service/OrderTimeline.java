package com.twiggy.orderingService.service;

import java.time.Duration;
import java.time.Instant;

import com.twiggy.orderingService.domain.OrderingData.Order;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class OrderTimeline {
    public enum Status { PLACED, ACCEPTED, PREPARING, OUT_FOR_DELIVERY, DELIVERED, CANCELLED }

    private final long accepted;
    private final long preparing;
    private final long outForDelivery;
    private final long delivered;

    public OrderTimeline(@Value("${twiggy.ordering.simulator.accepted-after-seconds:5}") long accepted,
                         @Value("${twiggy.ordering.simulator.preparing-after-seconds:15}") long preparing,
                         @Value("${twiggy.ordering.simulator.out-for-delivery-after-seconds:45}") long outForDelivery,
                         @Value("${twiggy.ordering.simulator.delivered-after-seconds:75}") long delivered) {
        if (accepted <= 0 || accepted >= preparing || preparing >= outForDelivery || outForDelivery >= delivered) {
            throw new IllegalArgumentException("Ordering simulator thresholds must increase from a positive value");
        }
        this.accepted = accepted;
        this.preparing = preparing;
        this.outForDelivery = outForDelivery;
        this.delivered = delivered;
    }

    public Status status(Order order, Instant now) {
        if (order.cancelledAt() != null) {
            return Status.CANCELLED;
        }
        long elapsed = Duration.between(order.placedAt(), now).getSeconds();
        if (elapsed >= delivered) {
            return Status.DELIVERED;
        }
        if (elapsed >= outForDelivery) {
            return Status.OUT_FOR_DELIVERY;
        }
        if (elapsed >= preparing) {
            return Status.PREPARING;
        }
        if (elapsed >= accepted) {
            return Status.ACCEPTED;
        }
        return Status.PLACED;
    }
}
