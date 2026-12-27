package com.twiggy.orderingService.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.twiggy.orderingService.model.Cart;
import com.twiggy.orderingService.model.PricedCart;
import com.twiggy.orderingService.model.Profile;
import com.twiggy.orderingService.repository.CartRepository;
import com.twiggy.orderingService.service.CartService.Constraints;
import com.twiggy.orderingService.service.CartService.Selection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class CartSelectionTests {
    private final UUID userId = UUID.randomUUID();
    private final UUID cartId = UUID.randomUUID();
    private final Cart cart = new Cart(cartId, userId, "R001", 4, 50000L, 25, Set.of("egg"), Map.of("D001", 2));
    private final Profile profile = new Profile(1, "Pune", null, null, null, "veg", Set.of(), 50000);
    private final CartRepository repository = mock(CartRepository.class);
    private final OrderingPolicyService policy = mock(OrderingPolicyService.class);
    private CartService service;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        service = new CartService(repository, policy, new TransactionTemplate(manager));
        when(repository.findForUpdateByUserId(userId)).thenReturn(Optional.of(cart));
        when(policy.fetchProfile(userId, "user-token")).thenReturn(profile);
    }

    @Test
    void replacesTheWholeCartAndRetainsOrTightensTheConstraints() {
        when(policy.evaluate(any(Cart.class), eq(profile), eq(false), eq(true), eq(false)))
                .thenReturn(pricing("R002"));
        var limits = new Constraints(true, 70000L, true, 20, Set.of("dairy"));

        var result = service.addSelection(userId, "user-token", selection("R002", true, limits));

        var quoted = ArgumentCaptor.forClass(Cart.class);
        verify(policy).evaluate(quoted.capture(), eq(profile), eq(false), eq(true), eq(false));
        assertThat(quoted.getValue().getRestaurantId()).isEqualTo("R002");
        assertThat(quoted.getValue().getItems()).isEqualTo(Map.of("D002", 1, "D003", 1));
        assertThat(cart.getItems()).isEqualTo(quoted.getValue().getItems());
        assertThat(cart.getRestaurantId()).isEqualTo("R002");
        assertThat(cart.getBudgetCapPaise()).isEqualTo(50000L);
        assertThat(cart.getMaxEtaMinutes()).isEqualTo(20);
        assertThat(cart.getExcludeAllergens()).containsExactlyInAnyOrder("egg", "dairy");
        assertThat(result.getCart().getRevision()).isEqualTo(5);
    }

    @Test
    void addsAllSelectionsAtTheCurrentRestaurantWithoutDroppingExistingQuantities() {
        when(policy.evaluate(any(Cart.class), eq(profile), eq(false), eq(true), eq(false)))
                .thenReturn(pricing("R001"));
        var selection = new Selection(cartId, 4, "R001", List.of("D001", "D002"), false, null);

        service.addSelection(userId, "user-token", selection);

        assertThat(cart.getItems()).isEqualTo(Map.of("D001", 3, "D002", 1));
        assertThat(cart.getRevision()).isEqualTo(5);
    }

    @Test
    void rejectsUnapprovedRestaurantChangeAndStaleSelectionBeforePricing() {
        assertThatThrownBy(() -> service.addSelection(userId, "user-token", selection("R002", false, null)))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("CART_RESTAURANT_MISMATCH"));
        var stale = new Selection(cartId, 3, "R002", List.of("D002"), true, null);
        assertThatThrownBy(() -> service.addSelection(userId, "user-token", stale))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("CART_CHANGED"));
        verify(policy, never()).evaluate(any(Cart.class), eq(profile), eq(false), eq(true), eq(false));
        assertThat(cart.getItems()).isEqualTo(Map.of("D001", 2));
        assertThat(cart.getRevision()).isEqualTo(4);
    }

    @Test
    void leavesTheOldCartIntactIfTheCandidateFailsPolicyValidation() {
        when(policy.evaluate(any(Cart.class), eq(profile), eq(false), eq(true), eq(false)))
                .thenThrow(new OrderingException(409, "ALLERGEN_CONFLICT", "One selected dish contains an allergen"));

        assertThatThrownBy(() -> service.addSelection(userId, "user-token", selection("R002", true, null)))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("ALLERGEN_CONFLICT"));
        assertThat(cart.getItems()).isEqualTo(Map.of("D001", 2));
        assertThat(cart.getRestaurantId()).isEqualTo("R001");
        assertThat(cart.getRevision()).isEqualTo(4);
    }

    @Test
    void rejectsAReplacementIfAnotherEditWinsDuringPricing() {
        when(policy.evaluate(any(Cart.class), eq(profile), eq(false), eq(true), eq(false)))
                .thenReturn(pricing("R002"));
        var concurrent = new Cart(cartId, userId, "R001", 5, 50000L, 25, Set.of("egg"), Map.of("D001", 3));
        when(repository.findForUpdateByUserId(userId)).thenReturn(Optional.of(cart)).thenReturn(Optional.of(concurrent));

        assertThatThrownBy(() -> service.addSelection(userId, "user-token", selection("R002", true, null)))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("CART_CHANGED"));
        assertThat(concurrent.getItems()).isEqualTo(Map.of("D001", 3));
        assertThat(concurrent.getRestaurantId()).isEqualTo("R001");
        assertThat(concurrent.getRevision()).isEqualTo(5);
    }

    private Selection selection(String restaurantId, boolean replace, Constraints limits) {
        return new Selection(cartId, 4, restaurantId, List.of("D002", "D003"), replace, limits);
    }

    private PricedCart pricing(String restaurantId) {
        return new PricedCart(restaurantId, "Test kitchen", 30000, 15, 10, null, null, List.of());
    }
}
