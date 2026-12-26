package com.twiggy.orderingService.service;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

import com.twiggy.orderingService.domain.OrderingData.Cart;
import com.twiggy.orderingService.domain.OrderingData.PricedCart;
import com.twiggy.orderingService.domain.OrderingData.Profile;
import com.twiggy.orderingService.domain.OrderingException;
import com.twiggy.orderingService.integration.OrderingPolicy;
import com.twiggy.orderingService.repository.OrderingStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CartService {
    public record Constraints(boolean changeBudget, Long budgetCapPaise, boolean changeEta,
                              Integer maxEtaMinutes, Set<String> excludeAllergens) {}

    public record CartView(Cart cart, PricedCart pricing) {}

    private final OrderingStore store;
    private final OrderingPolicy policy;
    private final TransactionTemplate transactions;

    public CartService(OrderingStore store, OrderingPolicy policy, TransactionTemplate transactions) {
        this.store = store;
        this.policy = policy;
        this.transactions = transactions;
    }

    public CartView view(UUID userId, String bearerToken) {
        Profile profile = policy.fetchProfile(userId, bearerToken);
        return viewWithBestEffortPricing(currentCart(userId), profile);
    }

    public CartView constrain(UUID userId, String bearerToken, Constraints constraints) {
        return edit(userId, bearerToken, cart -> withConstraints(cart, constraints));
    }

    public CartView add(UUID userId, String bearerToken, String dishId, int quantity, Constraints constraints) {
        return edit(userId, bearerToken, cart -> {
            Map<String, Integer> items = new HashMap<>(cart.items());
            int newQuantity = sumQuantities(items.getOrDefault(dishId, 0), quantity);
            items.put(dishId, newQuantity);
            return withConstraints(withItems(cart, items), constraints);
        });
    }

    public CartView setQuantity(UUID userId, String bearerToken, String dishId, int quantity) {
        return edit(userId, bearerToken, cart -> {
            requireItem(cart, dishId);
            Map<String, Integer> items = new HashMap<>(cart.items());
            items.put(dishId, quantity);
            return withItems(cart, items);
        });
    }

    public CartView swap(UUID userId, String bearerToken, String dishId, String replacementDishId) {
        return edit(userId, bearerToken, cart -> {
            int replacing = requireItem(cart, dishId);
            Map<String, Integer> items = new HashMap<>(cart.items());
            items.remove(dishId);
            items.put(replacementDishId, sumQuantities(items.getOrDefault(replacementDishId, 0), replacing));
            return withItems(cart, items);
        });
    }

    public CartView remove(UUID userId, String bearerToken, String dishId) {
        Profile profile = policy.fetchProfile(userId, bearerToken);
        Cart updated = transactions.execute(status -> {
            Cart current = store.lockCart(userId);
            requireItem(current, dishId);
            Map<String, Integer> items = new HashMap<>(current.items());
            items.remove(dishId);
            Cart next = advance(withItems(current, items), items.isEmpty() ? null : current.restaurantId());
            store.saveCart(next);
            return next;
        });
        return viewWithBestEffortPricing(updated, profile);
    }

    Cart currentCart(UUID userId) {
        return transactions.execute(status -> store.lockCart(userId));
    }

    private CartView edit(UUID userId, String bearerToken, UnaryOperator<Cart> change) {
        Profile profile = policy.fetchProfile(userId, bearerToken);
        Cart snapshot = currentCart(userId);
        Cart proposed = change.apply(snapshot);
        if (proposed.items().size() > 100) {
            throw new OrderingException(400, "TOO_MANY_CART_ITEMS", "A cart can contain up to 100 distinct dishes");
        }
        PricedCart pricing = policy.evaluate(proposed, profile, false, true);
        Cart updated = transactions.execute(status -> {
            Cart locked = store.lockCart(userId);
            requireSameRevision(locked, snapshot, "CART_CHANGED");
            if (proposed.equals(snapshot)) {
                return locked;
            }
            Cart next = advance(proposed, pricing.restaurantId());
            store.saveCart(next);
            return next;
        });
        return new CartView(updated, pricing);
    }

    private CartView viewWithBestEffortPricing(Cart cart, Profile profile) {
        try {
            return new CartView(cart, policy.evaluate(cart, profile, false, false));
        } catch (OrderingException unavailablePricing) {
            return new CartView(cart, null);
        }
    }

    static void requireSameRevision(Cart locked, Cart snapshot, String errorCode) {
        if (!locked.id().equals(snapshot.id()) || locked.revision() != snapshot.revision()) {
            throw new OrderingException(409, errorCode, "The cart changed. Fetch the latest cart and try again");
        }
    }

    private static Cart advance(Cart cart, String restaurantId) {
        return new Cart(cart.id(), cart.userId(), restaurantId, cart.revision() + 1, cart.budgetCapPaise(),
                cart.maxEtaMinutes(), cart.excludeAllergens(), cart.items());
    }

    private static Cart withItems(Cart cart, Map<String, Integer> items) {
        return new Cart(cart.id(), cart.userId(), cart.restaurantId(), cart.revision(), cart.budgetCapPaise(),
                cart.maxEtaMinutes(), cart.excludeAllergens(), items);
    }

    private static Cart withConstraints(Cart cart, Constraints constraints) {
        if (constraints == null) {
            return cart;
        }
        Set<String> exclusions = constraints.excludeAllergens() == null
                ? cart.excludeAllergens() : constraints.excludeAllergens();
        return new Cart(cart.id(), cart.userId(), cart.restaurantId(), cart.revision(),
                constraints.changeBudget() ? constraints.budgetCapPaise() : cart.budgetCapPaise(),
                constraints.changeEta() ? constraints.maxEtaMinutes() : cart.maxEtaMinutes(), exclusions, cart.items());
    }

    private static int requireItem(Cart cart, String dishId) {
        Integer quantity = cart.items().get(dishId);
        if (quantity == null) {
            throw new OrderingException(404, "CART_ITEM_NOT_FOUND", "The dish is not in this cart");
        }
        return quantity;
    }

    private static int sumQuantities(int current, int added) {
        try {
            return Math.addExact(current, added);
        } catch (ArithmeticException exception) {
            throw new OrderingException(400, "INVALID_QUANTITY", "The resulting quantity is too large");
        }
    }
}
