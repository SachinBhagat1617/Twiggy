package com.twiggy.orderingService.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.twiggy.orderingService.config.OrderingGatewayFilter;
import com.twiggy.orderingService.model.Cart;
import com.twiggy.orderingService.service.CartService;
import com.twiggy.orderingService.service.CartService.CartView;
import com.twiggy.orderingService.service.CheckoutService;
import com.twiggy.orderingService.service.OrderTimeline.Status;
import com.twiggy.orderingService.service.OrderingException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

class OrderingGatewayTests {
    private static final String ACTOR_HEADER = "X-Twiggy-Actor-Id";
    private static final String GATEWAY_KEY_HEADER = "X-Twiggy-Gateway-Key";
    private static final String ORIGINAL_TOKEN = "test.original.bearer";

    private final UUID actor = UUID.randomUUID();
    private final String gatewayKey = randomKey();
    private final CartService carts = mock(CartService.class);
    private final CheckoutService checkout = mock(CheckoutService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new OrderingController(carts, checkout))
            .setControllerAdvice(new OrderingErrorAdvice())
            .addFilters(new OrderingGatewayFilter(gatewayKey, JsonMapper.builder().build()))
            .build();

    @Test
    void rejectsDirectBearerAndSpoofedActor() throws Exception {
        mvc.perform(get("/api/cart").header(HttpHeaders.AUTHORIZATION, "Bearer " + ORIGINAL_TOKEN))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("GATEWAY_REQUIRED"));

        mvc.perform(get("/api/orders/{orderId}", UUID.randomUUID())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ORIGINAL_TOKEN)
                        .header(ACTOR_HEADER, actor.toString()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("GATEWAY_REQUIRED"));
        verifyNoInteractions(carts, checkout);
    }

    @Test
    void rejectsNonCanonicalOrDuplicatedGatewayIdentity() throws Exception {
        mvc.perform(get("/api/cart")
                        .header(GATEWAY_KEY_HEADER, gatewayKey)
                        .header(ACTOR_HEADER, "1-1-1-1-1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ORIGINAL_TOKEN))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/cart")
                        .header(GATEWAY_KEY_HEADER, gatewayKey, gatewayKey)
                        .header(ACTOR_HEADER, actor.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ORIGINAL_TOKEN))
                .andExpect(status().isForbidden());
        verifyNoInteractions(carts, checkout);
    }

    @Test
    void requiresTheOriginalBearerOnTrustedGatewayRequests() throws Exception {
        mvc.perform(get("/api/cart")
                        .header(GATEWAY_KEY_HEADER, gatewayKey)
                        .header(ACTOR_HEADER, actor.toString()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
        verifyNoInteractions(carts, checkout);
    }

    @Test
    void suppliesVerifiedActorAndUnmodifiedBearerToOrdering() throws Exception {
        UUID cartId = UUID.randomUUID();
        var cart = new Cart(cartId, actor, null, 0, null, null, Set.of(), Map.of());
        when(carts.view(actor, ORIGINAL_TOKEN)).thenReturn(new CartView(cart, null));

        mvc.perform(get("/api/cart")
                        .header(GATEWAY_KEY_HEADER, gatewayKey)
                        .header(ACTOR_HEADER, actor.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ORIGINAL_TOKEN))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.cartId").value(cartId.toString()));
        verify(carts).view(actor, ORIGINAL_TOKEN);
    }

    @Test
    void batchSelectionUsesTheExistingItemsRouteAndPreservesSingleDishAdds() throws Exception {
        UUID cartId = UUID.randomUUID();
        var cart = new Cart(cartId, actor, "R002", 5, null, null, Set.of(), Map.of("D002", 1, "D003", 1));
        when(carts.addSelection(eq(actor), eq(ORIGINAL_TOKEN), any())).thenReturn(new CartView(cart, null));
        when(carts.add(actor, ORIGINAL_TOKEN, "D004", 1, null, false)).thenReturn(new CartView(cart, null));

        mvc.perform(post("/api/cart/items").param("batch", "true").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"expectedCartId":"%s","expectedRevision":4,"restaurantId":"R002",
                                 "dishIds":["D002","D003"],"replace":true}
                                """.formatted(cartId))
                        .header(GATEWAY_KEY_HEADER, gatewayKey)
                        .header(ACTOR_HEADER, actor.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ORIGINAL_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(5));

        var selection = ArgumentCaptor.forClass(CartService.Selection.class);
        verify(carts).addSelection(eq(actor), eq(ORIGINAL_TOKEN), selection.capture());
        assertThat(selection.getValue().getExpectedCartId()).isEqualTo(cartId);
        assertThat(selection.getValue().getExpectedRevision()).isEqualTo(4);
        assertThat(selection.getValue().getRestaurantId()).isEqualTo("R002");
        assertThat(selection.getValue().getDishIds()).containsExactly("D002", "D003");
        assertThat(selection.getValue().isReplace()).isTrue();

        mvc.perform(post("/api/cart/items").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dishId\":\"D004\",\"quantity\":1}")
                        .header(GATEWAY_KEY_HEADER, gatewayKey)
                        .header(ACTOR_HEADER, actor.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ORIGINAL_TOKEN))
                .andExpect(status().isOk());
        verify(carts).add(actor, ORIGINAL_TOKEN, "D004", 1, null, false);
    }

    @Test
    void orderHistoryUsesTheVerifiedActorAndBoundsThePageSize() throws Exception {
        mvc.perform(get("/api/orders").header(HttpHeaders.AUTHORIZATION, "Bearer " + ORIGINAL_TOKEN))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/orders").param("limit", "51")
                        .header(GATEWAY_KEY_HEADER, gatewayKey)
                        .header(ACTOR_HEADER, actor.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ORIGINAL_TOKEN))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(checkout);

        when(checkout.history(actor, ORIGINAL_TOKEN, 2, 5)).thenReturn(List.of());
        mvc.perform(get("/api/orders").param("page", "2").param("limit", "5")
                        .header(GATEWAY_KEY_HEADER, gatewayKey)
                        .header(ACTOR_HEADER, actor.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ORIGINAL_TOKEN))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$").isEmpty());
        verify(checkout).history(actor, ORIGINAL_TOKEN, 2, 5);
    }

    @Test
    void demoAdvancementRejectsMissingOrInvalidExpectedStatusAndPassesTheVerifiedActor() throws Exception {
        UUID orderId = UUID.randomUUID();
        String uri = "/api/orders/{orderId}/demo/advance";
        for (String invalid : List.of("{}", "{\"expectedStatus\":2}", "{\"expectedStatus\":\"UNKNOWN\"}")) {
            mvc.perform(post(uri, orderId).contentType(MediaType.APPLICATION_JSON).content(invalid)
                            .header(GATEWAY_KEY_HEADER, gatewayKey)
                            .header(ACTOR_HEADER, actor.toString())
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + ORIGINAL_TOKEN))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(checkout);

        when(checkout.advanceDemoDelivery(actor, ORIGINAL_TOKEN, orderId, Status.PREPARING))
                .thenThrow(new OrderingException(409, "ORDER_STATUS_CHANGED", "The order status changed"));
        mvc.perform(post(uri, orderId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedStatus\":\"PREPARING\"}")
                        .header(GATEWAY_KEY_HEADER, gatewayKey)
                        .header(ACTOR_HEADER, actor.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ORIGINAL_TOKEN))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_STATUS_CHANGED"));
        verify(checkout).advanceDemoDelivery(actor, ORIGINAL_TOKEN, orderId, Status.PREPARING);
    }

    private static String randomKey() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
