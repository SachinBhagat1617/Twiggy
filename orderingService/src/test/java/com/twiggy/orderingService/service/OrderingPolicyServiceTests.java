package com.twiggy.orderingService.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.twiggy.orderingService.model.Cart;
import com.twiggy.orderingService.model.GroupCart;
import com.twiggy.orderingService.model.GroupMemberPolicy;
import com.twiggy.orderingService.model.Profile;
import com.twiggy.orderingService.repository.CartRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.reactive.MockClientHttpRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

class OrderingPolicyServiceTests {
    private static final UUID USER_ID = UUID.fromString("52fc7ae4-3be3-4f3d-ac27-94aa3f8e98be");
    private static final String UPSTREAM_KEY = Base64.getEncoder().encodeToString(new byte[32]);

    @Test
    void clearOnlyRemovesTheReviewedCartContents() {
        var existing = new Cart(UUID.randomUUID(), USER_ID, "R001", 4, 30_000L, 25,
                Set.of("peanut"), Map.of("D0001", 2));
        var repository = mock(CartRepository.class);
        var policy = mock(OrderingPolicyService.class);
        var manager = mock(PlatformTransactionManager.class);
        when(repository.findForUpdateByUserId(USER_ID)).thenReturn(Optional.of(existing));
        when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        var service = new CartService(repository, policy, new TransactionTemplate(manager));

        assertThatThrownBy(() -> service.clear(USER_ID, "user-token", 3))
                .isInstanceOfSatisfying(OrderingException.class, error -> {
                    assertThat(error.httpStatus()).isEqualTo(409);
                    assertThat(error.code()).isEqualTo("CART_CHANGED");
                });
        assertThat(existing.getItems()).containsEntry("D0001", 2);

        Cart cleared = service.clear(USER_ID, "user-token", 4).getCart();
        assertThat(cleared.getRevision()).isEqualTo(5);
        assertThat(cleared.getItems()).isEmpty();
        assertThat(cleared.getRestaurantId()).isNull();
        assertThat(cleared.getBudgetCapPaise()).isEqualTo(30_000L);
        assertThat(cleared.getMaxEtaMinutes()).isEqualTo(25);
        assertThat(cleared.getExcludeAllergens()).containsExactly("peanut");
        assertThat(service.clear(USER_ID, "user-token", 5).getCart().getRevision()).isEqualTo(5);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void forwardsBearerAndPrivateKeyToUserAndDecodesProfile(boolean evaluator) {
        OrderingPolicyService policy = policy(request -> {
            assertThat(request.method()).isEqualTo(HttpMethod.GET);
            assertThat(request.url().toString()).isEqualTo("http://user-service/internal/profiles/me");
            assertThat(request.headers().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer user-token");
            assertThat(request.headers().getFirst("X-Twiggy-Ordering-Key")).isEqualTo(UPSTREAM_KEY);
            return json(HttpStatus.OK, """
                    {
                      "userId": "52fc7ae4-3be3-4f3d-ac27-94aa3f8e98be",
                      "diet": "veg", "allergens": ["peanut"], "city": "Bengaluru",
                      "budget": 500.50, "profileRevision": 3,
                      "lat": 12.968013, "lng": 77.587095, "evaluator": %s
                    }
                    """.formatted(evaluator));
        });

        Profile profile = policy.fetchProfile(USER_ID, "user-token");

        assertThat(profile.getBudgetPaise()).isEqualTo(50_050);
        assertThat(profile.getAllergens()).containsExactly("peanut");
        assertThat(profile.getLat()).isEqualByComparingTo("12.968013");
        assertThat(profile.getLng()).isEqualByComparingTo("77.587095");
        assertThat(profile.isRegistered()).isEqualTo(!evaluator);
    }

    @Test
    void forwardsOnlyThePrivateKeyToCatalogueAndDecodesQuote() {
        OrderingPolicyService policy = policy(request -> {
            assertThat(request.method()).isEqualTo(HttpMethod.POST);
            assertThat(request.url().toString()).isEqualTo("http://catalogue-service/internal/catalogue/quotes");
            assertThat(request.headers().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
            assertThat(request.headers().getFirst("X-Twiggy-Ordering-Key")).isEqualTo(UPSTREAM_KEY);
            assertThat(request.headers().getFirst(HttpHeaders.AUTHORIZATION)).isNull();
            return json(HttpStatus.OK, """
                    {
                      "dishes": [{
                        "dishId": "D0001", "name": "Dosa", "vegType": "veg", "jainFriendly": false,
                        "allergenCodes": [], "pricePaise": 10000, "prepMinutes": 12,
                        "restaurant": {"restaurantId": "R001", "name": "Restaurant", "city": "Bengaluru", "open": true}
                      }],
                      "missingDishIds": [], "unknownExcludedAllergens": []
                    }
                    """);
        });
        Cart cart = new Cart(UUID.randomUUID(), USER_ID, "R001", 1, null, null, Set.of(), Map.of("D0001", 2));
        Profile profile = new Profile(1, "Bengaluru", null, null, null, "veg", Set.of(), 50_000);

        assertThat(policy.evaluate(cart, profile, false, true).getTotalPaise()).isEqualTo(20_000);
    }

    @Test
    void savedBudgetOptInStillEnforcesAnExplicitCartBudget() {
        OrderingPolicyService policy = policy(request -> json(HttpStatus.OK, """
                {
                  "dishes": [{
                    "dishId": "D0001", "name": "Dosa", "vegType": "veg", "jainFriendly": false,
                    "allergenCodes": [], "pricePaise": 30000, "prepMinutes": 12,
                    "restaurant": {"restaurantId": "R001", "name": "Restaurant", "city": "Bengaluru", "open": true}
                  }],
                  "missingDishIds": [], "unknownExcludedAllergens": []
                }
                """));
        Cart cart = new Cart(UUID.randomUUID(), USER_ID, "R001", 1, null, null, Set.of(), Map.of("D0001", 2));
        Cart capped = new Cart(cart.getId(), USER_ID, "R001", 2, 55_000L, null, Set.of(), cart.getItems());
        Profile profile = new Profile(1, "Bengaluru", null, null, null, "veg", Set.of(), 40_000);

        assertThatThrownBy(() -> policy.evaluate(cart, profile, false, true))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("BUDGET_EXCEEDED"));
        assertThat(policy.evaluate(cart, profile, false, true, true).getTotalPaise()).isEqualTo(60_000);
        assertThatThrownBy(() -> policy.evaluate(capped, profile, false, true, true))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("BUDGET_EXCEEDED"));
    }

    @Test
    void groupPolicyChecksHostAllergensAcrossTheCartAndGuestAllergensOnTheirOwnItems() {
        JsonMapper mapper = JsonMapper.builder().build();
        OrderingPolicyService policy = policy(request -> {
            var outbound = new MockClientHttpRequest(request.method(), request.url());
            return request.writeTo(outbound, ExchangeStrategies.withDefaults())
                    .then(Mono.defer(outbound::getBodyAsString))
                    .doOnNext(body -> {
                        var quote = mapper.readTree(body);
                        assertThat(quote.path("lat").decimalValue()).isEqualByComparingTo("12.97");
                        assertThat(quote.path("lng").decimalValue()).isEqualByComparingTo("77.58");
                    })
                    .then(json(HttpStatus.OK, """
                {
                  "dishes": [{
                    "dishId": "D0001", "name": "Dosa", "vegType": "veg", "jainFriendly": false,
                    "allergenCodes": ["peanut"], "pricePaise": 10000, "prepMinutes": 12,
                    "restaurant": {"restaurantId": "R001", "name": "Restaurant", "city": "Bengaluru",
                                   "open": true, "travelMinutes": 5}
                  }],
                  "missingDishIds": [], "unknownExcludedAllergens": []
                }
                """));
        });
        UUID guest = UUID.randomUUID();
        Instant now = Instant.now();
        GroupCart group = new GroupCart(USER_ID, "R001", "Bengaluru", "Test address",
                new BigDecimal("12.97"), new BigDecimal("77.58"), 50_000L, 30, now);
        group.addMember(guest, now);
        group.setItem(USER_ID, "D0001", 1, now);
        GroupMemberPolicy hostPolicy = memberPolicy(USER_ID);
        GroupMemberPolicy guestPolicy = memberPolicy(guest);
        Map<UUID, GroupMemberPolicy> policies = Map.of(USER_ID, hostPolicy, guest, guestPolicy);

        guestPolicy.setAllergens(Set.of("peanut"));
        assertThat(policy.evaluateGroup(group, policies, 50_000, true).getTotalPaise()).isEqualTo(10_000);

        group.setItem(guest, "D0001", 2, now);
        assertGroupAllergenConflict(policy, group, policies);

        guestPolicy.setAllergens(Set.of());
        var pricing = policy.evaluateGroup(group, policies, 50_000, true);
        assertThat(pricing.getItems()).singleElement().satisfies(item -> assertThat(item.getQuantity()).isEqualTo(3));
        assertThat(pricing.getTotalPaise()).isEqualTo(30_000);
        assertThat(pricing.getPrepMinutes()).isEqualTo(12);
        assertThat(pricing.getEtaMinutes()).isEqualTo(17);

        group.removeItem(USER_ID, "D0001", now);
        hostPolicy.setAllergens(Set.of("peanut"));
        assertGroupAllergenConflict(policy, group, policies);
    }

    @Test
    void groupPolicyAppliesDietToTheContributorOfEachDish() {
        OrderingPolicyService policy = policy(request -> json(HttpStatus.OK, """
                {
                  "dishes": [{
                    "dishId": "D0001", "name": "Dosa", "vegType": "veg", "jainFriendly": false,
                    "allergenCodes": [], "pricePaise": 10000, "prepMinutes": 12,
                    "restaurant": {"restaurantId": "R001", "name": "Restaurant", "city": "Bengaluru",
                                   "open": true, "travelMinutes": 5}
                  }, {
                    "dishId": "D0002", "name": "Butter Chicken", "vegType": "nonveg", "jainFriendly": false,
                    "allergenCodes": ["dairy"], "pricePaise": 15000, "prepMinutes": 20,
                    "restaurant": {"restaurantId": "R001", "name": "Restaurant", "city": "Bengaluru",
                                   "open": true, "travelMinutes": 5}
                  }],
                  "missingDishIds": [], "unknownExcludedAllergens": []
                }
                """));
        UUID guest = UUID.randomUUID();
        Instant now = Instant.now();
        GroupCart group = new GroupCart(USER_ID, "R001", "Bengaluru", "Test address",
                new BigDecimal("12.97"), new BigDecimal("77.58"), 50_000L, 30, now);
        group.addMember(guest, now);
        group.setItem(USER_ID, "D0001", 1, now);
        group.setItem(guest, "D0002", 1, now);
        GroupMemberPolicy guestPolicy = memberPolicy(guest);
        guestPolicy.setDiet("nonveg");
        Map<UUID, GroupMemberPolicy> policies = Map.of(USER_ID, memberPolicy(USER_ID), guest, guestPolicy);

        assertThat(policy.evaluateGroup(group, policies, 50_000, true).getTotalPaise()).isEqualTo(25_000);

        group.setItem(USER_ID, "D0002", 1, now);
        assertThatThrownBy(() -> policy.evaluateGroup(group, policies, 50_000, true))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("DIET_CONFLICT"));

        group.removeItem(USER_ID, "D0002", now);
        guestPolicy.setDiet("veg");
        assertThatThrownBy(() -> policy.evaluateGroup(group, policies, 50_000, true))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("DIET_CONFLICT"));
    }

    @ParameterizedTest
    @CsvSource({"Peanuts,peanut", "tree nuts,tree_nut", "tree-nuts,tree_nut", "custom-allergen,custom-allergen"})
    void rejectsCatalogueAllergensMatchingProfileCodesOrCommonAliases(String profileCode, String menuCode) {
        OrderingPolicyService policy = policy(request -> json(HttpStatus.OK, """
                {
                  "dishes": [{
                    "dishId": "D0001", "name": "Dosa", "vegType": "veg", "jainFriendly": false,
                    "allergenCodes": ["%s"], "pricePaise": 10000, "prepMinutes": 12,
                    "restaurant": {"restaurantId": "R001", "name": "Restaurant", "city": "Bengaluru", "open": true}
                  }],
                  "missingDishIds": [], "unknownExcludedAllergens": []
                }
                """.formatted(menuCode)));
        Cart cart = new Cart(UUID.randomUUID(), USER_ID, "R001", 1, null, null, Set.of(), Map.of("D0001", 1));
        Profile profile = new Profile(1, "Bengaluru", null, null, null, "veg", Set.of(profileCode), 50_000);

        assertThatThrownBy(() -> policy.evaluate(cart, profile, false, true, true))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("ALLERGEN_CONFLICT"));
    }

    @ParameterizedTest
    @CsvSource({"UNAUTHORIZED, 401, ACCOUNT_UNAVAILABLE", "FORBIDDEN, 503, USER_UNAVAILABLE", "OK, 503, USER_UNAVAILABLE"})
    void mapsUserErrorsAndMalformedResponses(HttpStatus upstreamStatus, int status, String code) {
        OrderingPolicyService policy = policy(request -> json(upstreamStatus, "malformed JSON"));

        assertThatThrownBy(() -> policy.fetchProfile(USER_ID, "user-token"))
                .isInstanceOfSatisfying(OrderingException.class, error -> {
                    assertThat(error.httpStatus()).isEqualTo(status);
                    assertThat(error.code()).isEqualTo(code);
                });
    }

    @Test
    @Timeout(10)
    void timesOutIfUpstreamDoesNotRespond() {
        OrderingPolicyService policy = policy(request -> Mono.never());

        assertThatThrownBy(() -> policy.fetchProfile(USER_ID, "user-token"))
                .isInstanceOfSatisfying(OrderingException.class, error -> {
                    assertThat(error.httpStatus()).isEqualTo(503);
                    assertThat(error.code()).isEqualTo("USER_UNAVAILABLE");
                });
    }

    private static OrderingPolicyService policy(ExchangeFunction exchange) {
        return new OrderingPolicyService(WebClient.builder().exchangeFunction(exchange),
                "http://user-service", "http://catalogue-service", UPSTREAM_KEY);
    }

    private static GroupMemberPolicy memberPolicy(UUID userId) {
        GroupMemberPolicy member = new GroupMemberPolicy();
        member.setUserId(userId);
        member.setDiet("veg");
        member.setAllergens(Set.of());
        member.setProfileRevision(0L);
        return member;
    }

    private static void assertGroupAllergenConflict(OrderingPolicyService policy, GroupCart group,
                                                    Map<UUID, GroupMemberPolicy> policies) {
        assertThatThrownBy(() -> policy.evaluateGroup(group, policies, 50_000, true))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("ALLERGEN_CONFLICT"));
    }

    private static Mono<ClientResponse> json(HttpStatus status, String body) {
        return Mono.just(ClientResponse.create(status)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .body(body).build());
    }
}
