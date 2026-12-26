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
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class CheckoutServiceTests {
    private static final Instant NOW = Instant.parse("2026-12-27T10:00:00Z");
    private static final String BEARER = "test-token";
    private static final BigDecimal LAT = new BigDecimal("12.97");
    private static final BigDecimal LNG = new BigDecimal("77.58");

    private final UUID userId = UUID.randomUUID();
    private final UUID confirmationId = UUID.randomUUID();
    private final Cart cart = new Cart(UUID.randomUUID(), userId, "R001", 3, null, null, Set.of(), Map.of("D0001", 1));
    private final Profile profile = new Profile(8, "Bengaluru", "Test address", LAT, LNG, "veg", Set.of(), 250_000, false);
    private final OrderingStore store = mock(OrderingStore.class);
    private final OrderingPolicy policy = mock(OrderingPolicy.class);
    private final CartService carts = mock(CartService.class);
    private CheckoutService checkout;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        checkout = new CheckoutService(carts, store, policy, new TransactionTemplate(manager),
                Clock.fixed(NOW, ZoneOffset.UTC), new OrderTimeline(5, 15, 45, 75), 300);
        when(policy.fetchProfile(userId, BEARER)).thenReturn(profile);
    }

    @Test
    void firstApprovalAboveThresholdRotatesTheConfirmationWithoutCreatingAnOrder() {
        Confirmation initial = confirmation(200_001, false, NOW.plusSeconds(60));
        stubCheckout(initial, 200_001);

        var result = checkout.place(userId, BEARER, confirmationId);

        assertThat(result.order()).isNull();
        assertThat(result.secondApproval().id()).isNotEqualTo(confirmationId);
        assertThat(result.secondApproval().secondApproval()).isTrue();
        assertThat(result.secondApproval().expiresAt()).isEqualTo(initial.expiresAt());
        verify(store).changeConfirmationState(confirmationId, "SUPERSEDED", NOW);
        verify(store).saveConfirmation(result.secondApproval(), confirmationId, NOW);
        verify(store, never()).insertOrder(any());
        verify(store, never()).saveCart(any());
    }

    @Test
    void exactlyTwoThousandRupeesPlacesAnOrderWithOneConfirmation() {
        stubCheckout(confirmation(200_000, false, NOW.plusSeconds(60)), 200_000);

        var result = checkout.place(userId, BEARER, confirmationId);

        assertThat(result.order().status()).isEqualTo(OrderTimeline.Status.PLACED);
        assertThat(result.order().order().totalPaise()).isEqualTo(200_000);
        assertThat(result.secondApproval()).isNull();
        verify(store).insertOrder(result.order().order());
        verify(store).changeConfirmationState(confirmationId, "CONSUMED", NOW);
        var cleared = ArgumentCaptor.forClass(Cart.class);
        verify(store).saveCart(cleared.capture());
        assertThat(cleared.getValue().items()).isEmpty();
        assertThat(cleared.getValue().revision()).isEqualTo(cart.revision() + 1);
    }

    @Test
    void changedQuoteCannotPlaceEvenWithTheSameProfileAndCartRevision() {
        stubCheckout(confirmation(12_000, false, NOW.plusSeconds(60)), 12_100);

        assertThatThrownBy(() -> checkout.place(userId, BEARER, confirmationId))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("CONFIRMATION_STALE"));
        verify(store, never()).insertOrder(any(Order.class));
    }

    @Test
    void expirationIsExclusiveAndStopsBeforeQuoting() {
        when(store.findConfirmation(confirmationId, userId)).thenReturn(confirmation(12_000, false, NOW));

        assertThatThrownBy(() -> checkout.place(userId, BEARER, confirmationId))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("CONFIRMATION_EXPIRED"));
        verify(policy, never()).evaluate(any(), eq(profile), eq(true), eq(true));
        verify(store, never()).insertOrder(any());
    }

    @Test
    void trackingUsesStoredPlacementTimeAndKeepsCancellationFinal() {
        OrderTimeline timeline = new OrderTimeline(5, 15, 45, 75);
        Order placed = testOrder(null);

        assertThat(timeline.status(placed, NOW.plusSeconds(4))).isEqualTo(OrderTimeline.Status.PLACED);
        assertThat(timeline.status(placed, NOW.plusSeconds(5))).isEqualTo(OrderTimeline.Status.ACCEPTED);
        assertThat(timeline.status(placed, NOW.plusSeconds(15))).isEqualTo(OrderTimeline.Status.PREPARING);
        assertThat(timeline.status(placed, NOW.plusSeconds(45))).isEqualTo(OrderTimeline.Status.OUT_FOR_DELIVERY);
        assertThat(timeline.status(placed, NOW.plusSeconds(75))).isEqualTo(OrderTimeline.Status.DELIVERED);
        assertThat(timeline.status(testOrder(NOW.plusSeconds(3)), NOW.plusSeconds(75)))
                .isEqualTo(OrderTimeline.Status.CANCELLED);
    }

    private Order testOrder(Instant cancelledAt) {
        return new Order(UUID.randomUUID(), userId, cart.id(), cart.revision(), confirmationId, "R001", "Test restaurant",
                profile.city(), profile.addressText(), LAT, LNG, 12_000, 20, NOW, cancelledAt,
                List.of(new Line("D0001", "Test dish", 1, 12_000)));
    }

    private Confirmation confirmation(long amount, boolean second, Instant expiresAt) {
        return new Confirmation(confirmationId, cart.id(), userId, cart.revision(), profile.revision(), amount, 20,
                expiresAt, second, "ACTIVE", Map.of("D0001", new QuotedLine(1, amount)));
    }

    private void stubCheckout(Confirmation confirmation, long newPrice) {
        when(store.findConfirmation(confirmationId, userId)).thenReturn(confirmation);
        when(store.lockConfirmation(confirmationId, userId)).thenReturn(confirmation);
        when(carts.currentCart(userId)).thenReturn(cart);
        when(store.lockCart(userId)).thenReturn(cart);
        when(policy.evaluate(cart, profile, true, true)).thenReturn(new PricedCart("R001", "Test restaurant", newPrice,
                20, LAT, LNG, List.of(new Line("D0001", "Test dish", 1, newPrice))));
    }
}
