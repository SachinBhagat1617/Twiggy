package com.twiggy.orderingService.service;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

import com.twiggy.orderingService.model.Cart;
import com.twiggy.orderingService.model.PricedCart;
import com.twiggy.orderingService.model.Profile;
import com.twiggy.orderingService.repository.CartRepository;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CartService {
    @Getter
    @AllArgsConstructor
    public static final class Constraints {
        private final boolean changeBudget;
        private final Long budgetCapPaise;
        private final boolean changeEta;
        private final Integer maxEtaMinutes;
        private final Set<String> excludeAllergens;
    }

    @Getter
    @AllArgsConstructor
    public static final class Selection {
        private final UUID expectedCartId;
        private final long expectedRevision;
        private final String restaurantId;
        private final List<String> dishIds;
        private final boolean replace;
        private final Constraints constraints;
    }

    @Getter
    @AllArgsConstructor
    public static final class CartView {
        private final Cart cart;
        private final PricedCart pricing;
    }

    private final CartRepository carts;
    private final OrderingPolicyService policy;
    private final TransactionTemplate transactions;

    public CartService(CartRepository carts, OrderingPolicyService policy, TransactionTemplate transactions) {
        this.carts = carts;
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

    public CartView add(UUID userId, String bearerToken, String dishId, int quantity, Constraints constraints,
                        boolean allowOverBudget) {
        return edit(userId, bearerToken, allowOverBudget, cart -> {
            Map<String, Integer> items = new HashMap<>(cart.getItems());
            int newQuantity = sumQuantities(items.getOrDefault(dishId, 0), quantity);
            items.put(dishId, newQuantity);
            return tightenConstraints(withItems(cart, items), constraints);
        });
    }

    public CartView addSelection(UUID userId, String bearerToken, Selection selection) {
        Set<String> dishIds = new HashSet<>(selection.getDishIds());
        if (dishIds.size() != selection.getDishIds().size()) {
            throw new OrderingException(400, "INVALID_CART_SELECTION", "Each selected dish must be listed once");
        }
        return edit(userId, bearerToken, cart -> {
            if (!cart.getId().equals(selection.getExpectedCartId()) || cart.getRevision() != selection.getExpectedRevision()) {
                throw new OrderingException(409, "CART_CHANGED", "The cart changed. Review the latest cart before adding dishes");
            }
            boolean changingRestaurant = !cart.getItems().isEmpty()
                    && !selection.getRestaurantId().equals(cart.getRestaurantId());
            if (changingRestaurant && !selection.isReplace()) {
                throw new OrderingException(409, "CART_RESTAURANT_MISMATCH", "A cart can contain dishes from only one restaurant");
            }
            if (selection.isReplace() && !changingRestaurant) {
                throw new OrderingException(409, "CART_CHANGED", "The cart is no longer switching restaurants");
            }
            Map<String, Integer> items = selection.isReplace() ? new HashMap<>() : new HashMap<>(cart.getItems());
            for (String dishId : dishIds) {
                items.put(dishId, sumQuantities(items.getOrDefault(dishId, 0), 1));
            }
            Cart selected = new Cart(cart.getId(), cart.getUserId(), selection.getRestaurantId(), cart.getRevision(),
                    cart.getBudgetCapPaise(), cart.getMaxEtaMinutes(), cart.getExcludeAllergens(), items);
            return tightenConstraints(selected, selection.getConstraints());
        });
    }

    public CartView setQuantity(UUID userId, String bearerToken, String dishId, int quantity) {
        return edit(userId, bearerToken, cart -> {
            requireItem(cart, dishId);
            Map<String, Integer> items = new HashMap<>(cart.getItems());
            items.put(dishId, quantity);
            return withItems(cart, items);
        });
    }

    public CartView swap(UUID userId, String bearerToken, String dishId, String replacementDishId) {
        return edit(userId, bearerToken, cart -> {
            int replacing = requireItem(cart, dishId);
            Map<String, Integer> items = new HashMap<>(cart.getItems());
            items.remove(dishId);
            items.put(replacementDishId, sumQuantities(items.getOrDefault(replacementDishId, 0), replacing));
            return withItems(cart, items);
        });
    }

    public CartView remove(UUID userId, String bearerToken, String dishId) {
        Profile profile = policy.fetchProfile(userId, bearerToken);
        Cart updated = transactions.execute(status -> {
            Cart current = lockCart(userId);
            requireItem(current, dishId);
            Map<String, Integer> items = new HashMap<>(current.getItems());
            items.remove(dishId);
            Cart next = advance(withItems(current, items), items.isEmpty() ? null : current.getRestaurantId());
            current.updateFrom(next, Instant.now());
            return next;
        });
        return viewWithBestEffortPricing(updated, profile);
    }

    public CartView clear(UUID userId, String bearerToken, long expectedRevision) {
        Profile profile = policy.fetchProfile(userId, bearerToken);
        Cart updated = transactions.execute(status -> {
            Cart current = lockCart(userId);
            if (current.getRevision() != expectedRevision) {
                throw new OrderingException(409, "CART_CHANGED", "The cart changed. Review the latest cart before clearing it");
            }
            if (current.getItems().isEmpty()) {
                return current.snapshot();
            }
            Cart next = advance(withItems(current, Map.of()), null);
            current.updateFrom(next, Instant.now());
            return next;
        });
        return viewWithBestEffortPricing(updated, profile);
    }

    Cart currentCart(UUID userId) {
        return transactions.execute(status -> lockCart(userId).snapshot());
    }

    Cart lockCart(UUID userId) {
        return carts.findForUpdateByUserId(userId).orElseGet(() -> {
            carts.insertIfMissing(UUID.randomUUID(), userId);
            return carts.findForUpdateByUserId(userId)
                    .orElseThrow(() -> new IllegalStateException("Cart was not found after creation"));
        });
    }

    private CartView edit(UUID userId, String bearerToken, UnaryOperator<Cart> change) {
        return edit(userId, bearerToken, false, change);
    }

    private CartView edit(UUID userId, String bearerToken, boolean allowOverBudget, UnaryOperator<Cart> change) {
        Profile profile = policy.fetchProfile(userId, bearerToken);
        Cart snapshot = currentCart(userId);
        Cart proposed = change.apply(snapshot);
        if (proposed.getItems().size() > 100) {
            throw new OrderingException(400, "TOO_MANY_CART_ITEMS", "A cart can contain up to 100 distinct dishes");
        }
        PricedCart pricing = policy.evaluate(proposed, profile, false, true, allowOverBudget);
        Cart updated = transactions.execute(status -> {
            Cart locked = lockCart(userId);
            requireSameRevision(locked, snapshot, "CART_CHANGED");
            if (proposed.hasSameContentsAs(snapshot)) {
                return locked.snapshot();
            }
            Cart next = advance(proposed, pricing.getRestaurantId());
            locked.updateFrom(next, Instant.now());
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
        if (!locked.getId().equals(snapshot.getId()) || locked.getRevision() != snapshot.getRevision()) {
            throw new OrderingException(409, errorCode, "The cart changed. Fetch the latest cart and try again");
        }
    }

    private static Cart advance(Cart cart, String restaurantId) {
        return new Cart(cart.getId(), cart.getUserId(), restaurantId, cart.getRevision() + 1, cart.getBudgetCapPaise(),
                cart.getMaxEtaMinutes(), cart.getExcludeAllergens(), cart.getItems());
    }

    private static Cart withItems(Cart cart, Map<String, Integer> items) {
        return new Cart(cart.getId(), cart.getUserId(), cart.getRestaurantId(), cart.getRevision(), cart.getBudgetCapPaise(),
                cart.getMaxEtaMinutes(), cart.getExcludeAllergens(), items);
    }

    private static Cart withConstraints(Cart cart, Constraints constraints) {
        if (constraints == null) {
            return cart;
        }
        Set<String> exclusions = constraints.getExcludeAllergens() == null
                ? cart.getExcludeAllergens() : constraints.getExcludeAllergens();
        return new Cart(cart.getId(), cart.getUserId(), cart.getRestaurantId(), cart.getRevision(),
                constraints.isChangeBudget() ? constraints.getBudgetCapPaise() : cart.getBudgetCapPaise(),
                constraints.isChangeEta() ? constraints.getMaxEtaMinutes() : cart.getMaxEtaMinutes(), exclusions, cart.getItems());
    }

    private static Cart tightenConstraints(Cart cart, Constraints constraints) {
        if (constraints == null) {
            return cart;
        }
        Set<String> exclusions = new HashSet<>(cart.getExcludeAllergens());
        if (constraints.getExcludeAllergens() != null) {
            exclusions.addAll(constraints.getExcludeAllergens());
        }
        Long budget = smallerLimit(cart.getBudgetCapPaise(),
                constraints.isChangeBudget() ? constraints.getBudgetCapPaise() : null);
        Integer eta = smallerLimit(cart.getMaxEtaMinutes(),
                constraints.isChangeEta() ? constraints.getMaxEtaMinutes() : null);
        return new Cart(cart.getId(), cart.getUserId(), cart.getRestaurantId(), cart.getRevision(),
                budget, eta, exclusions, cart.getItems());
    }

    private static <T extends Comparable<T>> T smallerLimit(T existing, T requested) {
        if (existing == null || (requested != null && requested.compareTo(existing) < 0)) {
            return requested;
        }
        return existing;
    }

    private static int requireItem(Cart cart, String dishId) {
        Integer quantity = cart.getItems().get(dishId);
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
