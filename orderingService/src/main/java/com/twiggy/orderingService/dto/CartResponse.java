package com.twiggy.orderingService.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.twiggy.orderingService.model.Cart;
import com.twiggy.orderingService.model.PricedCart;
import com.twiggy.orderingService.service.CartService.CartView;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public final class CartResponse {
    private final UUID cartId;
    private final long revision;
    private final String restaurantId;
    private final String restaurantName;
    private final List<LineItemResponse> items;
    private final BigDecimal total;
    private final String currency;
    private final Integer etaMinutes;
    private final Constraints constraints;
    private final boolean pricingAvailable;

    @Getter
    @AllArgsConstructor
    public static final class Constraints {
        private final BigDecimal budgetCap;
        private final Integer maxEtaMinutes;
        private final List<String> excludeAllergens;
    }

    public static CartResponse from(CartView view) {
        Cart cart = view.getCart();
        PricedCart pricing = view.getPricing();
        BigDecimal budgetCap = cart.getBudgetCapPaise() == null ? null : BigDecimal.valueOf(cart.getBudgetCapPaise(), 2);
        Constraints constraints = new Constraints(budgetCap, cart.getMaxEtaMinutes(),
                cart.getExcludeAllergens().stream().sorted().toList());
        if (pricing == null) {
            List<LineItemResponse> items = cart.getItems().entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .map(item -> new LineItemResponse(item.getKey(), null, item.getValue(), null, null)).toList();
            return new CartResponse(cart.getId(), cart.getRevision(), cart.getRestaurantId(), null, items,
                    null, "INR", null, constraints, false);
        }
        return new CartResponse(cart.getId(), cart.getRevision(), pricing.getRestaurantId(), pricing.getRestaurantName(),
                pricing.getItems().stream().map(LineItemResponse::from).toList(), BigDecimal.valueOf(pricing.getTotalPaise(), 2),
                "INR", pricing.getEtaMinutes(), constraints, true);
    }
}
