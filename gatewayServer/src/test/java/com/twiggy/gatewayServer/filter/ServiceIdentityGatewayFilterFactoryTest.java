package com.twiggy.gatewayServer.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.net.URI;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

class ServiceIdentityGatewayFilterFactoryTest {
    private static final String USER_KEY = testKey((byte) 1);
    private static final String CATALOGUE_KEY = testKey((byte) 2);
    private static final String ORDERING_KEY = testKey((byte) 3);
    private static final String JWT_SECRET = testKey((byte) 4);

    @Test
    void sendsCatalogueKeyToHttpsBindingWithImplicitPort() {
        var destination = URI.create("https://catalogue.example.com");
        var factory = new ServiceIdentityGatewayFilterFactory(USER_KEY, URI.create("lb://user-service"),
                CATALOGUE_KEY, destination, ORDERING_KEY, URI.create("lb://ordering-service"), JWT_SECRET);

        var forwarded = new AtomicReference<ServerWebExchange>();
        factory.apply(new Object()).filter(requestForCatalogue(destination), exchange -> {
            forwarded.set(exchange);
            return Mono.empty();
        }).block();
        assertThat(forwarded.get()).isNotNull();
        var headers = forwarded.get().getRequest().getHeaders();
        assertThat(headers.getFirst("X-Twiggy-Gateway-Key")).isEqualTo(CATALOGUE_KEY);
        assertThat(headers.containsHeader(HttpHeaders.AUTHORIZATION)).isFalse();
    }

    @Test
    void rejectsCatalogueRouteToAnotherPortBeforeForwarding() {
        var factory = new ServiceIdentityGatewayFilterFactory(USER_KEY, URI.create("lb://user-service"),
                CATALOGUE_KEY, URI.create("https://catalogue.example.com"), ORDERING_KEY,
                URI.create("lb://ordering-service"), JWT_SECRET);
        var chain = mock(GatewayFilterChain.class);

        assertThatThrownBy(() -> factory.apply(new Object())
                .filter(requestForCatalogue(URI.create("https://catalogue.example.com:8443")), chain).block())
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        verifyNoInteractions(chain);
    }

    @Test
    void rejectsGroupGenieRouteWithoutPrivateServiceCredential() {
        var factory = groupChatFactory();
        var chain = mock(GatewayFilterChain.class);
        assertThatThrownBy(() -> factory.apply(new Object()).filter(groupReplyRequest("invalid"), chain).block())
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verifyNoInteractions(chain);
    }

    @Test
    void authorizesGenieReplyAndRemovesItsPrivateCredentialBeforeForwarding() {
        var factory = groupChatFactory();
        var forwarded = new AtomicReference<ServerWebExchange>();
        factory.apply(new Object()).filter(groupReplyRequest("2TL3tUfWdIDqGWbUnIlH6OTIGIppfL6lBKqh+8ABMdg="),
                exchange -> {
                    forwarded.set(exchange);
                    return Mono.empty();
                }).block();
        assertThat(forwarded.get()).isNotNull();
        var headers = forwarded.get().getRequest().getHeaders();
        assertThat(headers.getFirst("X-Twiggy-Gateway-Key")).isEqualTo(ORDERING_KEY);
        assertThat(headers.containsHeader("X-Twiggy-Genie-Key")).isFalse();
    }

    private static ServiceIdentityGatewayFilterFactory groupChatFactory() {
        return new ServiceIdentityGatewayFilterFactory(USER_KEY, URI.create("lb://user-service"),
                CATALOGUE_KEY, URI.create("lb://catalogue-service"), ORDERING_KEY,
                URI.create("lb://ordering-service"), JWT_SECRET);
    }

    private static ServerWebExchange groupReplyRequest(String credential) {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/group-orders/11111111-1111-1111-1111-111111111111/chat/1/reply")
                .header("X-Twiggy-Genie-Key", credential));
        var route = Route.async().id("ordering-group-chat-genie")
                .uri("lb://ordering-service").predicate(request -> true).build();
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR, route);
        var jwt = Jwt.withTokenValue("test").header("alg", "HS256").subject("member").build();
        return exchange.mutate().principal(Mono.just(new JwtAuthenticationToken(jwt, java.util.List.of(), "member")))
                .build();
    }

    private static MockServerWebExchange requestForCatalogue(URI destination) {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/signup/options")
                .header(HttpHeaders.AUTHORIZATION, "Bearer unused"));
        var route = Route.async().id("catalogue-signup-options")
                .uri(destination).predicate(request -> true).build();
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR, route);
        return exchange;
    }

    private static String testKey(byte value) {
        var key = new byte[32];
        Arrays.fill(key, value);
        return Base64.getEncoder().encodeToString(key);
    }
}
