package com.twiggy.orderingService.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.twiggy.orderingService.domain.OrderingData.Cart;
import com.twiggy.orderingService.domain.OrderingData.Confirmation;
import com.twiggy.orderingService.domain.OrderingData.Line;
import com.twiggy.orderingService.domain.OrderingData.Order;
import com.twiggy.orderingService.domain.OrderingData.PricedCart;
import com.twiggy.orderingService.domain.OrderingData.Profile;
import com.twiggy.orderingService.domain.OrderingData.QuotedLine;
import com.twiggy.orderingService.domain.OrderingException;
import com.twiggy.orderingService.integration.OrderingPolicy;
import com.twiggy.orderingService.repository.OrderingStore;
import com.twiggy.orderingService.service.CartService.CartView;
import com.twiggy.orderingService.service.OrderTimeline.Status;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CheckoutService {
    private static final long SECOND_APPROVAL_THRESHOLD_PAISE = 200_000;

    public record Preview(CartView cart, UUID confirmationId, Instant expiresAt, boolean requiresReconfirmation) {}

    public record TrackedOrder(Order order, Status status) {}

    public record Placement(TrackedOrder order, Confirmation secondApproval) {}

    private final CartService carts;
    private final OrderingStore store;
    private final OrderingPolicy policy;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final OrderTimeline timeline;
    private final long confirmationTtlSeconds;

    public CheckoutService(CartService carts, OrderingStore store, OrderingPolicy policy, TransactionTemplate transactions,
                           Clock clock, OrderTimeline timeline,
                           @Value("${twiggy.ordering.confirmation-ttl-seconds:300}") long confirmationTtlSeconds) {
        if (confirmationTtlSeconds <= 0) {
            throw new IllegalArgumentException("Checkout confirmation TTL must be positive");
        }
        this.carts = carts;
        this.store = store;
        this.policy = policy;
        this.transactions = transactions;
        this.clock = clock;
        this.timeline = timeline;
        this.confirmationTtlSeconds = confirmationTtlSeconds;
    }

    public Preview preview(UUID userId, String bearerToken) {
        Profile profile = policy.fetchProfile(userId, bearerToken);
        Cart snapshot = carts.currentCart(userId);
        if (snapshot.items().isEmpty()) {
            throw new OrderingException(409, "CART_EMPTY", "Add a dish before previewing the order");
        }
        PricedCart pricing = policy.evaluate(snapshot, profile, true, true);
        Map<String, QuotedLine> lines = quotedLines(pricing);
        return transactions.execute(status -> {
            Cart locked = store.lockCart(userId);
            CartService.requireSameRevision(locked, snapshot, "CART_CHANGED");
            Instant now = now();
            Instant expiresAt = now.plusSeconds(confirmationTtlSeconds);
            Confirmation confirmation = new Confirmation(UUID.randomUUID(), locked.id(), userId, locked.revision(),
                    profile.revision(), pricing.totalPaise(), pricing.etaMinutes(), expiresAt, false, "ACTIVE", lines);
            store.saveConfirmation(confirmation, null, now);
            return new Preview(new CartView(locked, pricing), confirmation.id(), expiresAt,
                    needsSecondApproval(pricing.totalPaise()));
        });
    }

    public Placement place(UUID userId, String bearerToken, UUID confirmationId) {
        Profile profile = policy.fetchProfile(userId, bearerToken);
        Confirmation quote = store.findConfirmation(confirmationId, userId);
        requireActiveConfirmation(quote, now());
        Cart snapshot = carts.currentCart(userId);
        requireCurrentQuote(quote, snapshot, profile);
        PricedCart pricing = policy.evaluate(snapshot, profile, true, true);
        Map<String, QuotedLine> lines = quotedLines(pricing);
        return transactions.execute(status -> {
            Cart locked = store.lockCart(userId);
            Confirmation confirmation = store.lockConfirmation(confirmationId, userId);
            Instant now = now();
            requireActiveConfirmation(confirmation, now);
            CartService.requireSameRevision(locked, snapshot, "CONFIRMATION_STALE");
            requireCurrentQuote(confirmation, locked, profile);
            if (confirmation.totalPaise() != pricing.totalPaise() || confirmation.etaMinutes() != pricing.etaMinutes()
                    || !confirmation.lines().equals(lines)) {
                throw staleConfirmation();
            }
            if (needsSecondApproval(pricing.totalPaise()) && !confirmation.secondApproval()) {
                return rotateConfirmation(confirmation, now);
            }
            return createOrder(locked, confirmation, pricing, profile, now);
        });
    }

    public TrackedOrder track(UUID userId, String bearerToken, UUID orderId) {
        policy.fetchProfile(userId, bearerToken);
        Order order = requireOrder(store.findOrder(orderId, userId));
        return new TrackedOrder(order, timeline.status(order, now()));
    }

    public TrackedOrder cancel(UUID userId, String bearerToken, UUID orderId) {
        policy.fetchProfile(userId, bearerToken);
        return transactions.execute(transaction -> {
            Order order = requireOrder(store.lockOrder(orderId, userId));
            Instant now = now();
            Status status = timeline.status(order, now);
            if (status == Status.CANCELLED) {
                return new TrackedOrder(order, status);
            }
            if (status == Status.OUT_FOR_DELIVERY || status == Status.DELIVERED) {
                throw new OrderingException(409, "ORDER_NOT_CANCELLABLE", "The order has already left the restaurant");
            }
            store.cancelOrder(orderId, now);
            return new TrackedOrder(requireOrder(store.findOrder(orderId, userId)), Status.CANCELLED);
        });
    }

    private Placement rotateConfirmation(Confirmation confirmation, Instant now) {
        Confirmation next = new Confirmation(UUID.randomUUID(), confirmation.cartId(), confirmation.userId(),
                confirmation.cartRevision(), confirmation.profileRevision(), confirmation.totalPaise(),
                confirmation.etaMinutes(), confirmation.expiresAt(), true, "ACTIVE", confirmation.lines());
        store.changeConfirmationState(confirmation.id(), "SUPERSEDED", now);
        store.saveConfirmation(next, confirmation.id(), now);
        return new Placement(null, next);
    }

    private Placement createOrder(Cart cart, Confirmation confirmation, PricedCart pricing, Profile profile, Instant now) {
        Order order = new Order(UUID.randomUUID(), cart.userId(), cart.id(), cart.revision(), confirmation.id(),
                pricing.restaurantId(), pricing.restaurantName(), profile.city(), profile.addressText(),
                pricing.lat(), pricing.lng(), pricing.totalPaise(), pricing.etaMinutes(), now, null, pricing.items());
        store.insertOrder(order);
        store.changeConfirmationState(confirmation.id(), "CONSUMED", now);
        store.saveCart(new Cart(cart.id(), cart.userId(), null, cart.revision() + 1, null, null, Set.of(), Map.of()));
        return new Placement(new TrackedOrder(order, Status.PLACED), null);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static boolean needsSecondApproval(long totalPaise) {
        return totalPaise > SECOND_APPROVAL_THRESHOLD_PAISE;
    }

    private static Map<String, QuotedLine> quotedLines(PricedCart pricing) {
        Map<String, QuotedLine> lines = new HashMap<>();
        for (Line line : pricing.items()) {
            lines.put(line.dishId(), new QuotedLine(line.quantity(), line.unitPricePaise()));
        }
        return lines;
    }

    private static void requireActiveConfirmation(Confirmation confirmation, Instant now) {
        if (confirmation == null) {
            throw new OrderingException(404, "CONFIRMATION_NOT_FOUND", "The confirmation does not exist for this user");
        }
        if (!"ACTIVE".equals(confirmation.state())) {
            throw new OrderingException(409, "CONFIRMATION_USED", "The confirmation has already been used or replaced");
        }
        if (!now.isBefore(confirmation.expiresAt())) {
            throw new OrderingException(409, "CONFIRMATION_EXPIRED", "The confirmation expired. Preview the cart again");
        }
    }

    private static void requireCurrentQuote(Confirmation confirmation, Cart cart, Profile profile) {
        if (!confirmation.cartId().equals(cart.id()) || confirmation.cartRevision() != cart.revision()
                || confirmation.profileRevision() != profile.revision()) {
            throw staleConfirmation();
        }
    }

    private static OrderingException staleConfirmation() {
        return new OrderingException(409, "CONFIRMATION_STALE", "The cart, profile, or quote changed. Preview the cart again");
    }

    private static Order requireOrder(Order order) {
        if (order == null) {
            throw new OrderingException(404, "ORDER_NOT_FOUND", "The order does not exist for this user");
        }
        return order;
    }
}
