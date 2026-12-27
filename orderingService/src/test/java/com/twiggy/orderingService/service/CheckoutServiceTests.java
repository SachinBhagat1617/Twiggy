package com.twiggy.orderingService.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.twiggy.orderingService.dto.OrderResponse;
import com.twiggy.orderingService.model.Cart;
import com.twiggy.orderingService.model.Confirmation;
import com.twiggy.orderingService.model.GroupCart;
import com.twiggy.orderingService.model.Order;
import com.twiggy.orderingService.model.OrderItem;
import com.twiggy.orderingService.model.PricedCart;
import com.twiggy.orderingService.model.Profile;
import com.twiggy.orderingService.repository.ConfirmationRepository;
import com.twiggy.orderingService.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class CheckoutServiceTests {
    private static final Instant PLACED_AT = Instant.parse("2026-12-27T10:00:00Z");
    private static final String BEARER = "test-token";
    private static final BigDecimal LAT = new BigDecimal("12.97");
    private static final BigDecimal LNG = new BigDecimal("77.58");

    private final UUID userId = UUID.randomUUID();
    private final UUID confirmationId = UUID.randomUUID();
    private final Cart cart = new Cart(UUID.randomUUID(), userId, "R001", 3, null, null, Set.of(), Map.of("D0001", 1));
    private final Profile profile = new Profile(8, "Bengaluru", "Test address", LAT, LNG, "veg", Set.of(), 250_000);
    private final ConfirmationRepository confirmations = mock(ConfirmationRepository.class);
    private final OrderRepository orders = mock(OrderRepository.class);
    private final OrderingPolicyService policy = mock(OrderingPolicyService.class);
    private final CartService carts = mock(CartService.class);
    private final GroupCartService groupCarts = mock(GroupCartService.class);
    private TransactionTemplate transactions;
    private CheckoutService checkout;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        transactions = new TransactionTemplate(manager);
        checkout = checkoutWithDemo(false, new OrderTimeline(5, 15));
        when(policy.fetchProfile(userId, BEARER)).thenReturn(profile);
    }

    @Test
    void firstApprovalAboveThresholdRotatesTheConfirmationWithoutCreatingAnOrder() {
        Confirmation initial = confirmation(200_001, Instant.now().plusSeconds(3600));
        Cart locked = stubCheckout(initial, 200_001);
        UUID nextId = UUID.randomUUID();
        when(confirmations.save(any(Confirmation.class))).thenAnswer(call -> {
            Confirmation next = call.getArgument(0);
            ReflectionTestUtils.setField(next, "id", nextId);
            return next;
        });

        var result = checkout.place(userId, BEARER, confirmationId);

        assertThat(result.getOrder()).isNull();
        assertThat(result.getSecondApproval().getId()).isEqualTo(nextId).isNotEqualTo(confirmationId);
        assertThat(result.getSecondApproval().isSecondApproval()).isTrue();
        assertThat(result.getSecondApproval().getExpiresAt()).isEqualTo(initial.getExpiresAt());
        assertThat(result.getSecondApproval().getPriorConfirmationId()).isEqualTo(confirmationId);
        assertThat(initial.getState()).isEqualTo("SUPERSEDED");
        assertThat(locked.getItems()).isEqualTo(cart.getItems());
        assertThat(locked.getRevision()).isEqualTo(cart.getRevision());
        verify(confirmations).save(result.getSecondApproval());
        verify(orders, never()).save(any());
    }

    @Test
    void exactlyTwoThousandRupeesPlacesAnOrderWithOneConfirmation() {
        Confirmation confirmation = confirmation(200_000, Instant.now().plusSeconds(3600));
        Cart locked = stubCheckout(confirmation, 200_000);
        when(orders.save(any(Order.class))).thenAnswer(call -> call.getArgument(0));

        var result = checkout.place(userId, BEARER, confirmationId);

        assertThat(result.getOrder().getStatus()).isEqualTo(OrderTimeline.Status.PLACED);
        assertThat(result.getOrder().getOrder().getTotalPaise()).isEqualTo(200_000);
        assertThat(result.getOrder().getOrder().getPrepMinutes()).isEqualTo(12);
        assertThat(result.getOrder().getRemainingEtaMinutes()).isEqualTo(20L);
        assertThat(result.getOrder().getEstimatedDeliveryAt())
                .isEqualTo(result.getOrder().getOrder().getPlacedAt().plusSeconds(20 * 60));
        assertThat(result.getSecondApproval()).isNull();
        verify(orders).save(result.getOrder().getOrder());
        assertThat(confirmation.getState()).isEqualTo("CONSUMED");
        assertThat(confirmation.getConsumedAt()).isEqualTo(result.getOrder().getOrder().getPlacedAt());
        assertThat(locked.getItems()).isEmpty();
        assertThat(locked.getRevision()).isEqualTo(cart.getRevision() + 1);
    }

    @Test
    void personalCheckoutCanApproveAnOverBudgetQuoteOnlyAfterOptingInToItsPreview() {
        var lowBudget = new Profile(8, "Bengaluru", "Test address", LAT, LNG, "veg", Set.of(), 40_000);
        var pricing = new PricedCart("R001", "Test restaurant", 60_000, 20, 12, LAT, LNG,
                List.of(new OrderItem("D0001", "Test dish", 1, 60_000)));
        Cart locked = cart.snapshot();
        when(policy.fetchProfile(userId, BEARER)).thenReturn(lowBudget);
        when(carts.currentCart(userId)).thenReturn(cart);
        when(carts.lockCart(userId)).thenReturn(locked);
        when(policy.evaluate(cart, lowBudget, true, true, false)).thenThrow(
                new OrderingException(409, "BUDGET_EXCEEDED", "Cart exceeds saved budget"));
        when(policy.evaluate(cart, lowBudget, true, true, true)).thenReturn(pricing);
        when(confirmations.save(any(Confirmation.class))).thenAnswer(call -> {
            Confirmation saved = call.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", confirmationId);
            return saved;
        });
        when(orders.save(any(Order.class))).thenAnswer(call -> call.getArgument(0));

        assertThatThrownBy(() -> checkout.preview(userId, BEARER, false))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("BUDGET_EXCEEDED"));
        verify(confirmations, never()).save(any());

        var preview = checkout.preview(userId, BEARER, true);
        assertThat(preview.isOverBudget()).isTrue();
        assertThat(preview.getBudgetPaise()).isEqualTo(40_000);
        assertThat(preview.isRequiresReconfirmation()).isFalse();
        verify(orders, never()).save(any());

        var confirmation = ArgumentCaptor.forClass(Confirmation.class);
        verify(confirmations).save(confirmation.capture());
        Confirmation saved = confirmation.getValue();
        when(confirmations.findByIdAndUserId(preview.getConfirmationId(), userId)).thenReturn(Optional.of(saved));
        when(confirmations.findForUpdateByIdAndUserId(preview.getConfirmationId(), userId)).thenReturn(Optional.of(saved));
        var result = checkout.place(userId, BEARER, preview.getConfirmationId());
        assertThat(result.getOrder().getOrder().getTotalPaise()).isEqualTo(60_000);
        assertThat(result.getSecondApproval()).isNull();
        assertThat(saved.getState()).isEqualTo("CONSUMED");
    }

    @Test
    void groupCheckoutNeedsHostReconfirmationAndPlacesAtTheGroupDeliverySnapshot() {
        UUID guest = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        BigDecimal groupLat = new BigDecimal("12.94");
        BigDecimal groupLng = new BigDecimal("77.55");
        GroupCart group = new GroupCart(userId, "R001", "Bengaluru", "Host address when group was created",
                groupLat, groupLng, 250_000L, 30, PLACED_AT);
        ReflectionTestUtils.setField(group, "id", groupId);
        group.addMember(guest, PLACED_AT);
        group.setItem(guest, "D0001", 1, PLACED_AT);
        var lines = List.of(new OrderItem("D0001", "Test dish", 1, 200_001));
        var pricing = new PricedCart("R001", "Test restaurant", 200_001, 22, 12, groupLat, groupLng, lines);
        var memberVersions = "{\"%s\":8,\"%s\":1}".formatted(userId, guest);
        Instant created = Instant.now();
        Confirmation initial = new Confirmation(null, groupId, userId, group.getRevision(), profile.getRevision(),
                pricing.getTotalPaise(), pricing.getEtaMinutes(), created, created.plusSeconds(300), null, memberVersions, lines);
        ReflectionTestUtils.setField(initial, "id", confirmationId);
        when(policy.fetchProfile(guest, BEARER)).thenReturn(new Profile(1, "Mumbai", "Guest address",
                new BigDecimal("19.07"), new BigDecimal("72.87"), "veg", Set.of(), 250_000));
        when(confirmations.findByIdAndUserId(confirmationId, guest)).thenReturn(Optional.empty());
        when(confirmations.findByIdAndUserId(confirmationId, userId)).thenReturn(Optional.of(initial));
        when(confirmations.findForUpdateByIdAndUserId(confirmationId, userId)).thenReturn(Optional.of(initial));
        when(groupCarts.lock(groupId)).thenReturn(group);
        when(groupCarts.quoteForCheckout(groupId, userId, BEARER, profile))
                .thenReturn(new GroupCartService.CheckoutQuote(group.snapshot(), pricing, memberVersions));
        when(confirmations.save(any(Confirmation.class))).thenAnswer(call -> {
            Confirmation next = call.getArgument(0);
            ReflectionTestUtils.setField(next, "id", UUID.randomUUID());
            return next;
        });

        assertThatThrownBy(() -> checkout.place(guest, BEARER, confirmationId))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("CONFIRMATION_NOT_FOUND"));
        var firstApproval = checkout.place(userId, BEARER, confirmationId);
        assertThat(firstApproval.getOrder()).isNull();
        verify(orders, never()).save(any());

        Confirmation second = firstApproval.getSecondApproval();
        when(confirmations.findByIdAndUserId(second.getId(), userId)).thenReturn(Optional.of(second));
        when(confirmations.findForUpdateByIdAndUserId(second.getId(), userId)).thenReturn(Optional.of(second));
        when(orders.save(any(Order.class))).thenAnswer(call -> call.getArgument(0));
        Order placed = checkout.place(userId, BEARER, second.getId()).getOrder().getOrder();

        assertThat(placed.getUserId()).isEqualTo(userId);
        assertThat(placed.getAddressText()).isEqualTo("Host address when group was created");
        assertThat(placed.getLat()).isEqualByComparingTo(groupLat);
        assertThat(placed.getLng()).isEqualByComparingTo(groupLng);
        assertThat(placed.getEtaMinutes()).isEqualTo(22);
        assertThat(second.getState()).isEqualTo("CONSUMED");
        verify(groupCarts).finalizeGroup(group, placed.getPlacedAt());
    }

    @Test
    void changedQuoteCannotPlaceEvenWithTheSameProfileAndCartRevision() {
        stubCheckout(confirmation(12_000, Instant.now().plusSeconds(3600)), 12_100);

        assertThatThrownBy(() -> checkout.place(userId, BEARER, confirmationId))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("CONFIRMATION_STALE"));
        verify(orders, never()).save(any(Order.class));
    }

    @Test
    void aChangedItemPriceRequiresANewPreviewEvenWhenTheTotalIsTheSame() {
        Cart twoDishCart = new Cart(cart.getId(), userId, "R001", cart.getRevision(), null, null,
                Set.of(), Map.of("D0001", 1, "D0002", 1));
        Confirmation original = confirmation(30_000, Instant.now().plusSeconds(3600),
                List.of(new OrderItem("D0001", "Dosa", 1, 12_000), new OrderItem("D0002", "Idli", 1, 18_000)));
        PricedCart current = new PricedCart("R001", "Test restaurant", 30_000, 20, 12, LAT, LNG,
                List.of(new OrderItem("D0001", "Dosa", 1, 13_000), new OrderItem("D0002", "Idli", 1, 17_000)));
        stubCheckout(original, twoDishCart, current);

        assertThatThrownBy(() -> checkout.place(userId, BEARER, confirmationId))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("CONFIRMATION_STALE"));
        verify(orders, never()).save(any(Order.class));
    }

    @Test
    void expiredConfirmationStopsBeforeQuoting() {
        when(confirmations.findByIdAndUserId(confirmationId, userId))
                .thenReturn(Optional.of(confirmation(12_000, Instant.EPOCH)));

        assertThatThrownBy(() -> checkout.place(userId, BEARER, confirmationId))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("CONFIRMATION_EXPIRED"));
        verify(policy, never()).evaluate(any(), eq(profile), eq(true), eq(true));
        verify(orders, never()).save(any());
    }

    @Test
    void historyPaginatesOwnedPersonalAndGroupOrdersAndUsesTheCurrentSimulatorStatus() {
        Instant now = Instant.now();
        UUID group = UUID.randomUUID();
        Order active = historyOrder(null, now.minusSeconds(20));
        Order cancelledGroup = historyOrder(group, now.minusSeconds(60));
        cancelledGroup.cancel(now.minusSeconds(45));
        Order delivered = historyOrder(null, now.minusSeconds(3600));
        List<UUID> ids = List.of(active.getId(), cancelledGroup.getId(), delivered.getId());
        when(orders.findHistoryIds(userId, PageRequest.of(1, 3))).thenReturn(ids);
        when(orders.findDistinctByUserIdAndIdInOrderByPlacedAtDescIdDesc(userId, ids))
                .thenReturn(List.of(active, cancelledGroup, delivered));

        var result = checkout.history(userId, BEARER, 1, 3);

        assertThat(result).extracting(CheckoutService.TrackedOrder::getStatus).containsExactly(
                OrderTimeline.Status.PREPARING, OrderTimeline.Status.CANCELLED, OrderTimeline.Status.DELIVERED);
        assertThat(result).extracting(row -> row.getOrder().getId()).containsExactlyElementsOf(ids);
        assertThat(result.get(1).getOrder().getGroupCartId()).isEqualTo(group);
        assertThat(result.get(1).getRemainingEtaMinutes()).isNull();
        assertThat(result.get(2).getRemainingEtaMinutes()).isZero();
        verify(orders).findHistoryIds(userId, PageRequest.of(1, 3));
        verify(orders).findDistinctByUserIdAndIdInOrderByPlacedAtDescIdDesc(userId, ids);
    }

    @Test
    void demoDeliveryRequiresTheFlagARegisteredAccountAndAnOwnedOrder() {
        UUID orderId = UUID.randomUUID();
        assertThatThrownBy(() -> checkout.advanceDemoDelivery(userId, BEARER, orderId, OrderTimeline.Status.PLACED))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("DEMO_DELIVERY_DISABLED"));

        CheckoutService demo = checkoutWithDemo(true, new OrderTimeline(5, 15));
        assertThatThrownBy(() -> demo.advanceDemoDelivery(userId, BEARER, orderId, OrderTimeline.Status.PLACED))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("DEMO_DELIVERY_FORBIDDEN"));
        verify(orders, never()).findForUpdateByIdAndUserId(any(), any());

        registerDemoActor();
        when(orders.findForUpdateByIdAndUserId(orderId, userId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> demo.advanceDemoDelivery(userId, BEARER, orderId, OrderTimeline.Status.PLACED))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("ORDER_NOT_FOUND"));
    }

    @Test
    void demoDeliveryMovesOneStageAtATimeRejectsAStaleRetryAndTracksEarlyDelivery() {
        registerDemoActor();
        var demo = checkoutWithDemo(true, new OrderTimeline(300, 600));
        Order order = historyOrder(null, Instant.now());
        UUID orderId = order.getId();
        when(orders.findForUpdateByIdAndUserId(orderId, userId)).thenReturn(Optional.of(order));
        when(orders.findByIdAndUserId(orderId, userId)).thenReturn(Optional.of(order));
        when(orders.findHistoryIds(userId, PageRequest.of(0, 20))).thenReturn(List.of(orderId));
        when(orders.findDistinctByUserIdAndIdInOrderByPlacedAtDescIdDesc(userId, List.of(orderId))).thenReturn(List.of(order));

        assertThat(OrderResponse.from(demo.track(userId, BEARER, orderId)).isDemoAdvanceAvailable()).isTrue();
        assertThat(OrderResponse.from(demo.history(userId, BEARER, 0, 20).getFirst()).isDemoAdvanceAvailable()).isTrue();
        assertThat(OrderResponse.from(checkout.track(userId, BEARER, orderId)).isDemoAdvanceAvailable()).isFalse();

        var accepted = demo.advanceDemoDelivery(userId, BEARER, orderId, OrderTimeline.Status.PLACED);
        assertThat(accepted.getStatus()).isEqualTo(OrderTimeline.Status.ACCEPTED);
        assertThat(accepted.getOrder().getDemoDeliveryStage()).isEqualTo(Order.DemoDeliveryStage.ACCEPTED);
        assertThatThrownBy(() -> demo.advanceDemoDelivery(userId, BEARER, orderId, OrderTimeline.Status.PLACED))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("ORDER_STATUS_CHANGED"));
        assertThat(demo.track(userId, BEARER, orderId).getStatus()).isEqualTo(OrderTimeline.Status.ACCEPTED);

        assertThat(demo.advanceDemoDelivery(userId, BEARER, orderId, OrderTimeline.Status.ACCEPTED).getStatus())
                .isEqualTo(OrderTimeline.Status.PREPARING);
        assertThat(demo.advanceDemoDelivery(userId, BEARER, orderId, OrderTimeline.Status.PREPARING).getStatus())
                .isEqualTo(OrderTimeline.Status.OUT_FOR_DELIVERY);
        assertThatThrownBy(() -> demo.cancel(userId, BEARER, orderId))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("ORDER_NOT_CANCELLABLE"));

        var delivered = demo.advanceDemoDelivery(userId, BEARER, orderId, OrderTimeline.Status.OUT_FOR_DELIVERY);
        assertThat(delivered.getStatus()).isEqualTo(OrderTimeline.Status.DELIVERED);
        assertThat(delivered.getRemainingEtaMinutes()).isZero();
        assertThat(delivered.getEstimatedDeliveryAt()).isEqualTo(order.getDemoDeliveredAt());
        assertThat(delivered.getOrder().getPlacedAt()).isEqualTo(order.getPlacedAt());
        assertThat(delivered.getOrder().getEtaMinutes()).isEqualTo(20);
        assertThat(OrderResponse.from(delivered).isDemoAdvanceAvailable()).isFalse();
        assertThat(checkout.track(userId, BEARER, orderId).getStatus()).isEqualTo(OrderTimeline.Status.DELIVERED);
        assertThatThrownBy(() -> demo.advanceDemoDelivery(userId, BEARER, orderId, OrderTimeline.Status.DELIVERED))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("ORDER_DEMO_TERMINAL"));
    }

    @Test
    void automaticDeliveryOvertakesAStaleDemoFloorAndCancelledOrdersCannotAdvance() {
        registerDemoActor();
        var timeline = new OrderTimeline(5, 15);
        Order order = historyOrder(null, PLACED_AT);
        order.advanceDemoDelivery(Order.DemoDeliveryStage.ACCEPTED, PLACED_AT);
        assertThat(timeline.status(order, PLACED_AT)).isEqualTo(OrderTimeline.Status.ACCEPTED);
        assertThat(timeline.status(order, PLACED_AT.plusSeconds(15))).isEqualTo(OrderTimeline.Status.PREPARING);
        assertThat(timeline.status(order, PLACED_AT.plusSeconds(20 * 60))).isEqualTo(OrderTimeline.Status.DELIVERED);

        order.cancel(PLACED_AT.plusSeconds(2));
        when(orders.findForUpdateByIdAndUserId(order.getId(), userId)).thenReturn(Optional.of(order));
        var demo = checkoutWithDemo(true, timeline);
        assertThatThrownBy(() -> demo.advanceDemoDelivery(userId, BEARER, order.getId(), OrderTimeline.Status.CANCELLED))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("ORDER_DEMO_TERMINAL"));
        assertThat(order.getDemoDeliveryStage()).isEqualTo(Order.DemoDeliveryStage.ACCEPTED);
    }

    @Test
    void trackingUsesTheSavedPrepAndDeliveryTimes() {
        OrderTimeline timeline = new OrderTimeline(5, 15);
        Order placed = testOrder(10, null);

        assertThat(timeline.status(placed, PLACED_AT.plusSeconds(4))).isEqualTo(OrderTimeline.Status.PLACED);
        assertThat(timeline.status(placed, PLACED_AT.plusSeconds(5))).isEqualTo(OrderTimeline.Status.ACCEPTED);
        assertThat(timeline.status(placed, PLACED_AT.plusSeconds(15))).isEqualTo(OrderTimeline.Status.PREPARING);
        assertThat(timeline.status(placed, PLACED_AT.plusSeconds(10 * 60 - 1))).isEqualTo(OrderTimeline.Status.PREPARING);
        assertThat(timeline.status(placed, PLACED_AT.plusSeconds(10 * 60))).isEqualTo(OrderTimeline.Status.OUT_FOR_DELIVERY);
        assertThat(timeline.status(placed, PLACED_AT.plusSeconds(20 * 60 - 1))).isEqualTo(OrderTimeline.Status.OUT_FOR_DELIVERY);
        assertThat(timeline.status(placed, PLACED_AT.plusSeconds(20 * 60))).isEqualTo(OrderTimeline.Status.DELIVERED);
        Instant arrival = timeline.estimatedDeliveryAt(placed);
        assertThat(arrival).isEqualTo(PLACED_AT.plusSeconds(20 * 60));
        assertThat(OrderTimeline.remainingEtaMinutes(arrival, PLACED_AT)).isEqualTo(20);
        assertThat(OrderTimeline.remainingEtaMinutes(arrival, arrival.minusSeconds(60).minusMillis(1))).isEqualTo(2);
        assertThat(OrderTimeline.remainingEtaMinutes(arrival, arrival.minusSeconds(60))).isEqualTo(1);
        assertThat(OrderTimeline.remainingEtaMinutes(arrival, arrival)).isZero();
        assertThat(timeline.status(testOrder(12, PLACED_AT.plusSeconds(3)), PLACED_AT.plusSeconds(20 * 60)))
                .isEqualTo(OrderTimeline.Status.CANCELLED);
    }

    @Test
    void olderOrdersEstimateTheirDispatchFromTheSavedEta() {
        OrderTimeline timeline = new OrderTimeline(5, 15);
        Order olderOrder = testOrder(null, null);

        assertThat(timeline.status(olderOrder, PLACED_AT.plusSeconds(12 * 60 - 1))).isEqualTo(OrderTimeline.Status.PREPARING);
        assertThat(timeline.status(olderOrder, PLACED_AT.plusSeconds(12 * 60))).isEqualTo(OrderTimeline.Status.OUT_FOR_DELIVERY);
        assertThat(timeline.status(olderOrder, PLACED_AT.plusSeconds(20 * 60))).isEqualTo(OrderTimeline.Status.DELIVERED);
        assertThat(timeline.estimatedDeliveryAt(olderOrder)).isEqualTo(PLACED_AT.plusSeconds(20 * 60));
    }

    private Order testOrder(Integer prepMinutes, Instant cancelledAt) {
        Order order = new Order(userId, cart.getId(), cart.getRevision(), confirmationId, "R001", "Test restaurant",
                profile.getCity(), profile.getAddressText(), LAT, LNG, 12_000, 20, prepMinutes, PLACED_AT,
                List.of(new OrderItem("D0001", "Test dish", 1, 12_000)));
        if (cancelledAt != null) {
            order.cancel(cancelledAt);
        }
        return order;
    }

    private Order historyOrder(UUID groupId, Instant placedAt) {
        UUID cartId = groupId == null ? cart.getId() : null;
        Order order = new Order(userId, cartId, groupId, 1, UUID.randomUUID(), "R001", "Test restaurant",
                "Bengaluru", "Test address", LAT, LNG, 12_000, 20, 12, placedAt,
                List.of(new OrderItem("D0001", "Test dish", 1, 12_000)));
        ReflectionTestUtils.setField(order, "id", UUID.randomUUID());
        return order;
    }

    private CheckoutService checkoutWithDemo(boolean enabled, OrderTimeline timeline) {
        return new CheckoutService(carts, groupCarts, confirmations, orders, policy, transactions, timeline, 300, enabled);
    }

    private void registerDemoActor() {
        when(policy.fetchProfile(userId, BEARER)).thenReturn(new Profile(8, "Bengaluru", "Test address", LAT, LNG,
                "veg", Set.of(), 250_000, true));
    }

    private Confirmation confirmation(long amount, Instant expiresAt) {
        return confirmation(amount, expiresAt, List.of(new OrderItem("D0001", "Test dish", 1, amount)));
    }

    private Confirmation confirmation(long amount, Instant expiresAt, List<OrderItem> items) {
        Confirmation confirmation = new Confirmation(cart.getId(), userId, cart.getRevision(), profile.getRevision(),
                amount, 20, expiresAt.minusSeconds(300), expiresAt, null, items);
        ReflectionTestUtils.setField(confirmation, "id", confirmationId);
        return confirmation;
    }

    private Cart stubCheckout(Confirmation confirmation, long newPrice) {
        return stubCheckout(confirmation, cart, new PricedCart("R001", "Test restaurant", newPrice, 20, 12, LAT, LNG,
                List.of(new OrderItem("D0001", "Test dish", 1, newPrice))));
    }

    private Cart stubCheckout(Confirmation confirmation, Cart currentCart, PricedCart pricing) {
        when(confirmations.findByIdAndUserId(confirmationId, userId)).thenReturn(Optional.of(confirmation));
        when(confirmations.findForUpdateByIdAndUserId(confirmationId, userId)).thenReturn(Optional.of(confirmation));
        when(carts.currentCart(userId)).thenReturn(currentCart);
        Cart locked = currentCart.snapshot();
        when(carts.lockCart(userId)).thenReturn(locked);
        when(policy.evaluate(currentCart, profile, true, true, false)).thenReturn(pricing);
        return locked;
    }
}
