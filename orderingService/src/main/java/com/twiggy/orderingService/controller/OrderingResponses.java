package com.twiggy.orderingService.controller;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.twiggy.orderingService.domain.OrderingData.Cart;
import com.twiggy.orderingService.domain.OrderingData.Line;
import com.twiggy.orderingService.domain.OrderingData.Order;
import com.twiggy.orderingService.domain.OrderingData.PricedCart;
import com.twiggy.orderingService.service.CartService.CartView;
import com.twiggy.orderingService.service.CheckoutService.Preview;
import com.twiggy.orderingService.service.CheckoutService.TrackedOrder;
import com.twiggy.orderingService.service.OrderTimeline.Status;

final class OrderingResponses {
    private OrderingResponses() {}

    record CartLine(String dishId, String name, int quantity, BigDecimal unitPrice, BigDecimal total) {
        static CartLine from(Line line) {
            BigDecimal unitPrice = rupees(line.unitPricePaise());
            return new CartLine(line.dishId(), line.name(), line.quantity(), unitPrice,
                    unitPrice.multiply(BigDecimal.valueOf(line.quantity())));
        }
    }

    record Constraints(BigDecimal budgetCap, Integer maxEtaMinutes, List<String> excludeAllergens) {}

    record CartResponse(UUID cartId, long revision, String restaurantId, String restaurantName, List<CartLine> items,
                        BigDecimal total, String currency, Integer etaMinutes, Constraints constraints,
                        boolean pricingAvailable) {
        static CartResponse from(CartView view) {
            Cart cart = view.cart();
            PricedCart pricing = view.pricing();
            Constraints constraints = new Constraints(rupees(cart.budgetCapPaise()), cart.maxEtaMinutes(),
                    cart.excludeAllergens().stream().sorted().toList());
            if (pricing == null) {
                List<CartLine> items = cart.items().entrySet().stream().sorted(Map.Entry.comparingByKey())
                        .map(item -> new CartLine(item.getKey(), null, item.getValue(), null, null)).toList();
                return new CartResponse(cart.id(), cart.revision(), cart.restaurantId(), null, items,
                        null, "INR", null, constraints, false);
            }
            return new CartResponse(cart.id(), cart.revision(), pricing.restaurantId(), pricing.restaurantName(),
                    pricing.items().stream().map(CartLine::from).toList(), rupees(pricing.totalPaise()),
                    "INR", pricing.etaMinutes(), constraints, true);
        }
    }

    record PreviewResponse(CartResponse cart, UUID confirmationId, Instant expiresAt, boolean requiresReconfirmation) {
        static PreviewResponse from(Preview result) {
            return new PreviewResponse(CartResponse.from(result.cart()), result.confirmationId(), result.expiresAt(),
                    result.requiresReconfirmation());
        }
    }

    record Delivery(String city, String addressText, BigDecimal lat, BigDecimal lng, int etaMinutes) {}

    record OrderResponse(UUID orderId, Status status, String restaurantId, String restaurantName, List<CartLine> items,
                         BigDecimal total, String currency, Delivery delivery, Instant placedAt, Instant cancelledAt) {
        static OrderResponse from(TrackedOrder result) {
            Order order = result.order();
            Delivery delivery = new Delivery(order.city(), order.addressText(), order.lat(), order.lng(), order.etaMinutes());
            return new OrderResponse(order.id(), result.status(), order.restaurantId(), order.restaurantName(),
                    order.items().stream().map(CartLine::from).toList(), rupees(order.totalPaise()), "INR", delivery,
                    order.placedAt(), order.cancelledAt());
        }
    }

    record ReconfirmationResponse(String code, String message, UUID confirmationId, Instant expiresAt) {}

    record ErrorResponse(String code, String message) {}

    private static BigDecimal rupees(Long paise) {
        return paise == null ? null : BigDecimal.valueOf(paise, 2);
    }
}
