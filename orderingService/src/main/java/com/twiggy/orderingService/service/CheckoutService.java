package com.twiggy.orderingService.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.twiggy.orderingService.model.Cart;
import com.twiggy.orderingService.model.Confirmation;
import com.twiggy.orderingService.model.GroupCart;
import com.twiggy.orderingService.model.Order;
import com.twiggy.orderingService.model.Order.DemoDeliveryStage;
import com.twiggy.orderingService.model.PricedCart;
import com.twiggy.orderingService.model.Profile;
import com.twiggy.orderingService.repository.ConfirmationRepository;
import com.twiggy.orderingService.repository.OrderRepository;
import com.twiggy.orderingService.service.CartService.CartView;
import com.twiggy.orderingService.service.OrderTimeline.Status;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CheckoutService {
    private static final long SECOND_APPROVAL_THRESHOLD_PAISE = 200_000;

    @Getter
    @AllArgsConstructor
    public static final class Preview {
        private final CartView cart;
        private final UUID confirmationId;
        private final Instant expiresAt;
        private final boolean requiresReconfirmation;
        private final long budgetPaise;

        public boolean isOverBudget() {
            return cart.getPricing().getTotalPaise() > budgetPaise;
        }
    }

    @Getter
    @AllArgsConstructor
    public static final class GroupPreview {
        private final GroupCartService.View view;
        private final UUID confirmationId;
        private final Instant expiresAt;
        private final boolean requiresReconfirmation;
    }

    @Getter
    @AllArgsConstructor
    public static final class TrackedOrder {
        private final Order order;
        private final Status status;
        private final Instant estimatedDeliveryAt;
        private final Long remainingEtaMinutes;
        private final boolean demoAdvanceAvailable;
    }

    @Getter
    @AllArgsConstructor
    public static final class Placement {
        private final TrackedOrder order;
        private final Confirmation secondApproval;
        private final Long personalBudgetPaise;
    }

    private final CartService carts;
    private final GroupCartService groupCarts;
    private final ConfirmationRepository confirmations;
    private final OrderRepository orders;
    private final OrderingPolicyService policy;
    private final TransactionTemplate transactions;
    private final OrderTimeline timeline;
    private final long confirmationTtlSeconds;
    private final boolean demoDeliveryEnabled;

    public CheckoutService(CartService carts, GroupCartService groupCarts, ConfirmationRepository confirmations, OrderRepository orders,
                           OrderingPolicyService policy, TransactionTemplate transactions, OrderTimeline timeline,
                           @Value("${twiggy.ordering.confirmation-ttl-seconds:300}") long confirmationTtlSeconds,
                           @Value("${twiggy.ordering.simulator.demo-enabled:false}") boolean demoDeliveryEnabled) {
        if (confirmationTtlSeconds <= 0) {
            throw new IllegalArgumentException("Checkout confirmation TTL must be positive");
        }
        this.carts = carts;
        this.groupCarts = groupCarts;
        this.confirmations = confirmations;
        this.orders = orders;
        this.policy = policy;
        this.transactions = transactions;
        this.timeline = timeline;
        this.confirmationTtlSeconds = confirmationTtlSeconds;
        this.demoDeliveryEnabled = demoDeliveryEnabled;
    }

    public Preview preview(UUID userId, String bearerToken, boolean allowOverBudget) {
        Profile profile = policy.fetchProfile(userId, bearerToken);
        Cart snapshot = carts.currentCart(userId);
        if (snapshot.getItems().isEmpty()) {
            throw new OrderingException(409, "CART_EMPTY", "Add a dish before previewing the order");
        }
        PricedCart pricing = policy.evaluate(snapshot, profile, true, true, allowOverBudget);
        return transactions.execute(status -> {
            Cart locked = carts.lockCart(userId);
            CartService.requireSameRevision(locked, snapshot, "CART_CHANGED");
            Instant now = now();
            Instant expiresAt = now.plusSeconds(confirmationTtlSeconds);
            Confirmation confirmation = new Confirmation(locked.getId(), userId, locked.getRevision(),
                    profile.getRevision(), pricing.getTotalPaise(), pricing.getEtaMinutes(), now, expiresAt, null,
                    pricing.getItems());
            Confirmation saved = confirmations.save(confirmation);
            return new Preview(new CartView(locked.snapshot(), pricing), saved.getId(), expiresAt,
                    needsSecondApproval(pricing.getTotalPaise()), profile.getBudgetPaise());
        });
    }

    public Placement place(UUID userId, String bearerToken, UUID confirmationId) {
        Profile profile = policy.fetchProfile(userId, bearerToken);
        Confirmation quote = requireActiveConfirmation(confirmations.findByIdAndUserId(confirmationId, userId), now());
        if (quote.getGroupCartId() != null) {
            return placeGroup(userId, bearerToken, profile, quote);
        }
        Cart snapshot = carts.currentCart(userId);
        requireCurrentQuote(quote, snapshot, profile);
        // Only an opt-in preview can issue a confirmation above the budget at this profile revision.
        boolean allowOverBudget = quote.getTotalPaise() > profile.getBudgetPaise();
        PricedCart pricing = policy.evaluate(snapshot, profile, true, true, allowOverBudget);
        return transactions.execute(status -> {
            Cart locked = carts.lockCart(userId);
            Optional<Confirmation> lockedConfirmation = confirmations.findForUpdateByIdAndUserId(confirmationId, userId);
            Instant now = now();
            Confirmation confirmation = requireActiveConfirmation(lockedConfirmation, now);
            CartService.requireSameRevision(locked, snapshot, "CONFIRMATION_STALE");
            requireCurrentQuote(confirmation, locked, profile);
            requireQuoteTerms(confirmation, pricing);
            if (needsSecondApproval(pricing.getTotalPaise()) && !confirmation.isSecondApproval()) {
                return new Placement(null, rotateConfirmation(confirmation, now), profile.getBudgetPaise());
            }
            return createOrder(locked, confirmation, pricing, profile, now);
        });
    }

    public GroupPreview previewGroup(UUID groupId, UUID actor, String bearerToken) {
        Profile profile = policy.fetchProfile(actor, bearerToken);
        GroupCartService.CheckoutQuote quote = groupCarts.quoteForCheckout(groupId, actor, bearerToken, profile);
        PricedCart pricing = quote.getPricing();
        return transactions.execute(status -> {
            GroupCart locked = groupCarts.lock(groupId);
            GroupCartService.requireHost(locked, actor);
            GroupCartService.requireRevision(locked, quote.getGroup().getRevision(), "GROUP_CART_CHANGED");
            GroupCartService.requireOpen(locked);
            Instant now = now();
            Instant expiresAt = now.plusSeconds(confirmationTtlSeconds);
            Confirmation saved = confirmations.save(new Confirmation(null, groupId, actor, locked.getRevision(),
                    profile.getRevision(), pricing.getTotalPaise(), pricing.getEtaMinutes(), now, expiresAt, null,
                    quote.getMemberProfileVersions(), pricing.getItems()));
            return new GroupPreview(new GroupCartService.View(locked.snapshot(), pricing), saved.getId(), expiresAt,
                    needsSecondApproval(pricing.getTotalPaise()));
        });
    }

    private Placement placeGroup(UUID actor, String bearer, Profile profile, Confirmation quote) {
        UUID groupId = quote.getGroupCartId();
        GroupCartService.CheckoutQuote current = groupCarts.quoteForCheckout(groupId, actor, bearer, profile);
        PricedCart pricing = current.getPricing();
        requireGroupQuote(quote, current.getGroup(), profile, current.getMemberProfileVersions());
        return transactions.execute(status -> {
            GroupCart locked = groupCarts.lock(groupId);
            Optional<Confirmation> lockedConfirmation = confirmations.findForUpdateByIdAndUserId(quote.getId(), actor);
            Instant now = now();
            Confirmation confirmation = requireActiveConfirmation(lockedConfirmation, now);
            GroupCartService.requireHost(locked, actor);
            requireGroupQuote(confirmation, locked, profile, current.getMemberProfileVersions());
            GroupCartService.requireOpen(locked);
            requireQuoteTerms(confirmation, pricing);
            if (needsSecondApproval(pricing.getTotalPaise()) && !confirmation.isSecondApproval()) {
                return new Placement(null, rotateConfirmation(confirmation, now), null);
            }
            Order order = orders.save(new Order(actor, null, locked.getId(), locked.getRevision(), confirmation.getId(),
                    pricing.getRestaurantId(), pricing.getRestaurantName(), locked.getCity(), locked.getAddressText(),
                    pricing.getLat(), pricing.getLng(), pricing.getTotalPaise(), pricing.getEtaMinutes(), pricing.getPrepMinutes(),
                    now, pricing.getItems()));
            confirmation.changeState("CONSUMED", now);
            groupCarts.finalizeGroup(locked, now);
            return new Placement(tracking(order, now, profile), null, null);
        });
    }

    public TrackedOrder track(UUID userId, String bearerToken, UUID orderId) {
        Profile profile = policy.fetchProfile(userId, bearerToken);
        Order order = requireOrder(orders.findByIdAndUserId(orderId, userId));
        return tracking(order, now(), profile);
    }

    public List<TrackedOrder> history(UUID userId, String bearerToken, int page, int limit) {
        Profile profile = policy.fetchProfile(userId, bearerToken);
        if ((long) page * limit > Integer.MAX_VALUE) {
            throw new OrderingException(400, "INVALID_ORDER_PAGE", "The requested order page offset is too large");
        }
        Instant asOf = now();
        return transactions.execute(transaction -> {
            List<UUID> ids = orders.findHistoryIds(userId, PageRequest.of(page, limit));
            if (ids.isEmpty()) {
                return List.of();
            }
            return orders.findDistinctByUserIdAndIdInOrderByPlacedAtDescIdDesc(userId, ids).stream()
                    .map(Order::snapshot)
                    .map(order -> tracking(order, asOf, profile))
                    .toList();
        });
    }

    public List<Order> recentDelivered(UUID userId, String bearerToken) {
        policy.fetchProfile(userId, bearerToken);
        return transactions.execute(transaction -> orders.findRecentDeliveredPersonalOrders(userId, now()).stream()
                .map(Order::snapshot)
                .toList());
    }

    public TrackedOrder cancel(UUID userId, String bearerToken, UUID orderId) {
        Profile profile = policy.fetchProfile(userId, bearerToken);
        return transactions.execute(transaction -> {
            Order order = requireOrder(orders.findForUpdateByIdAndUserId(orderId, userId));
            Instant now = now();
            Status status = timeline.status(order, now);
            if (status == Status.CANCELLED) {
                return tracking(order.snapshot(), now, profile);
            }
            if (status == Status.OUT_FOR_DELIVERY || status == Status.DELIVERED) {
                throw new OrderingException(409, "ORDER_NOT_CANCELLABLE", "The order has already left the restaurant");
            }
            order.cancel(now);
            return tracking(order.snapshot(), now, profile);
        });
    }

    public TrackedOrder advanceDemoDelivery(UUID userId, String bearerToken, UUID orderId, Status expectedStatus) {
        if (!demoDeliveryEnabled) {
            throw new OrderingException(403, "DEMO_DELIVERY_DISABLED", "Demo delivery controls are disabled");
        }
        Profile profile = policy.fetchProfile(userId, bearerToken);
        if (!profile.isRegistered()) {
            throw new OrderingException(403, "DEMO_DELIVERY_FORBIDDEN", "Only registered accounts can use demo delivery controls");
        }
        return transactions.execute(transaction -> {
            Order order = requireOrder(orders.findForUpdateByIdAndUserId(orderId, userId));
            Instant now = now();
            Status current = timeline.status(order, now);
            DemoDeliveryStage next = switch (current) {
                case PLACED -> DemoDeliveryStage.ACCEPTED;
                case ACCEPTED -> DemoDeliveryStage.PREPARING;
                case PREPARING -> DemoDeliveryStage.OUT_FOR_DELIVERY;
                case OUT_FOR_DELIVERY -> DemoDeliveryStage.DELIVERED;
                case DELIVERED, CANCELLED -> throw new OrderingException(409, "ORDER_DEMO_TERMINAL",
                        "A delivered or cancelled order cannot be advanced");
            };
            if (current != expectedStatus) {
                throw new OrderingException(409, "ORDER_STATUS_CHANGED", "The order status changed. Refresh it before advancing");
            }
            order.advanceDemoDelivery(next, now);
            return tracking(order.snapshot(), now, profile);
        });
    }

    private Confirmation rotateConfirmation(Confirmation confirmation, Instant now) {
        Confirmation next = new Confirmation(confirmation.getCartId(), confirmation.getGroupCartId(), confirmation.getUserId(),
                confirmation.getCartRevision(), confirmation.getProfileRevision(), confirmation.getTotalPaise(),
                confirmation.getEtaMinutes(), now, confirmation.getExpiresAt(), confirmation.getId(),
                confirmation.getMemberProfileVersions(), confirmation.getItems());
        confirmation.changeState("SUPERSEDED", now);
        return confirmations.save(next);
    }

    private Placement createOrder(Cart cart, Confirmation confirmation, PricedCart pricing, Profile profile, Instant now) {
        Order order = new Order(cart.getUserId(), cart.getId(), cart.getRevision(), confirmation.getId(),
                pricing.getRestaurantId(), pricing.getRestaurantName(), profile.getCity(), profile.getAddressText(),
                pricing.getLat(), pricing.getLng(), pricing.getTotalPaise(), pricing.getEtaMinutes(), pricing.getPrepMinutes(),
                now, pricing.getItems());
        Order saved = orders.save(order);
        confirmation.changeState("CONSUMED", now);
        cart.clearAfterOrder(now);
        return new Placement(tracking(saved, now, profile), null, null);
    }

    private TrackedOrder tracking(Order order, Instant now, Profile profile) {
        Status status = timeline.status(order, now);
        if (status == Status.CANCELLED) {
            return new TrackedOrder(order, status, null, null, false);
        }
        Instant estimatedDeliveryAt = timeline.estimatedDeliveryAt(order);
        if (status == Status.DELIVERED) {
            return new TrackedOrder(order, status, estimatedDeliveryAt, 0L, false);
        }
        return new TrackedOrder(order, status, estimatedDeliveryAt, OrderTimeline.remainingEtaMinutes(estimatedDeliveryAt, now),
                demoDeliveryEnabled && profile.isRegistered());
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private static boolean needsSecondApproval(long totalPaise) {
        return totalPaise > SECOND_APPROVAL_THRESHOLD_PAISE;
    }

    private static Confirmation requireActiveConfirmation(Optional<Confirmation> result, Instant now) {
        Confirmation confirmation = result.orElseThrow(() -> new OrderingException(
                404, "CONFIRMATION_NOT_FOUND", "The confirmation does not exist for this user"));
        if (!"ACTIVE".equals(confirmation.getState())) {
            throw new OrderingException(409, "CONFIRMATION_USED", "The confirmation has already been used or replaced");
        }
        if (!now.isBefore(confirmation.getExpiresAt())) {
            throw new OrderingException(409, "CONFIRMATION_EXPIRED", "The confirmation expired. Preview the cart again");
        }
        return confirmation;
    }

    private static void requireCurrentQuote(Confirmation confirmation, Cart cart, Profile profile) {
        if (!confirmation.getCartId().equals(cart.getId()) || confirmation.getCartRevision() != cart.getRevision()
                || confirmation.getProfileRevision() != profile.getRevision()) {
            throw staleConfirmation();
        }
    }

    private static void requireGroupQuote(Confirmation confirmation, GroupCart group, Profile profile, String memberVersions) {
        if (!group.getId().equals(confirmation.getGroupCartId()) || group.getRevision() != confirmation.getCartRevision()
                || profile.getRevision() != confirmation.getProfileRevision()
                || !Objects.equals(memberVersions, confirmation.getMemberProfileVersions())) {
            throw staleConfirmation();
        }
    }

    private static void requireQuoteTerms(Confirmation confirmation, PricedCart pricing) {
        if (confirmation.getTotalPaise() != pricing.getTotalPaise() || confirmation.getEtaMinutes() != pricing.getEtaMinutes()
                || !confirmation.matchesItems(pricing.getItems())) {
            throw staleConfirmation();
        }
    }

    private static OrderingException staleConfirmation() {
        return new OrderingException(409, "CONFIRMATION_STALE", "The cart, profile, or quote changed. Preview the cart again");
    }

    private static Order requireOrder(Optional<Order> result) {
        return result.orElseThrow(() -> new OrderingException(404, "ORDER_NOT_FOUND", "The order does not exist for this user"));
    }
}
