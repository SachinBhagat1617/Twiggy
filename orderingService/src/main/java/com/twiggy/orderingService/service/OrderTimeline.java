package com.twiggy.orderingService.service;

import java.time.Duration;
import java.time.Instant;

import com.twiggy.orderingService.model.Order;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class OrderTimeline {
    public enum Status { PLACED, ACCEPTED, PREPARING, OUT_FOR_DELIVERY, DELIVERED, CANCELLED }

    private final long accepted;
    private final long preparing;

    public OrderTimeline(@Value("${twiggy.ordering.simulator.accepted-after-seconds:5}") long accepted,
                         @Value("${twiggy.ordering.simulator.preparing-after-seconds:15}") long preparing) {
        if (accepted <= 0 || accepted >= preparing) {
            throw new IllegalArgumentException("Acceptance must be positive and before preparation starts");
        }
        this.accepted = accepted;
        this.preparing = preparing;
    }

    public Status status(Order order, Instant now) {
        if (order.getCancelledAt() != null) {
            return Status.CANCELLED;
        }
        Status automatic = automaticStatus(order, now);
        var floor = order.getDemoDeliveryStage();
        if (floor == null) {
            return automatic;
        }
        Status demo = Status.valueOf(floor.name());
        return demo.compareTo(automatic) > 0 ? demo : automatic;
    }

    private Status automaticStatus(Order order, Instant now) {
        long elapsed = Math.max(0, Duration.between(order.getPlacedAt(), now).getSeconds());
        long deliverySeconds = Duration.ofMinutes(order.getEtaMinutes()).getSeconds();
        if (elapsed >= deliverySeconds) {
            return Status.DELIVERED;
        }
        Integer prepMinutes = order.getPrepMinutes();
        // Older orders use the original dispatch-to-delivery proportion when prep was not saved.
        long handoff = prepMinutes == null ? deliverySeconds * 3 / 5 : Duration.ofMinutes(prepMinutes).getSeconds();
        if (elapsed >= handoff) {
            return Status.OUT_FOR_DELIVERY;
        }
        // Keep acceptance and preparation within the quoted kitchen time when using custom thresholds.
        long preparingAt = Math.min(preparing, handoff - 1);
        if (elapsed >= preparingAt) {
            return Status.PREPARING;
        }
        if (elapsed >= Math.min(accepted, preparingAt - 1)) {
            return Status.ACCEPTED;
        }
        return Status.PLACED;
    }

    public Instant estimatedDeliveryAt(Order order) {
        Instant estimated = order.getPlacedAt().plus(Duration.ofMinutes(order.getEtaMinutes()));
        Instant demoDeliveredAt = order.getDemoDeliveredAt();
        return demoDeliveredAt != null && demoDeliveredAt.isBefore(estimated) ? demoDeliveredAt : estimated;
    }

    static long remainingEtaMinutes(Instant estimatedDeliveryAt, Instant now) {
        Duration remaining = Duration.between(now, estimatedDeliveryAt);
        if (remaining.isNegative() || remaining.isZero()) {
            return 0;
        }
        long minutes = remaining.toMinutes();
        return remaining.minusMinutes(minutes).isZero() ? minutes : minutes + 1;
    }
}
