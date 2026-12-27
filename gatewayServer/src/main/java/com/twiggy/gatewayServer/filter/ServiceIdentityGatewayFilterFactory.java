package com.twiggy.gatewayServer.filter;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.OrderedGatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.authentication.AbstractOAuth2TokenAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;

@Component
public class ServiceIdentityGatewayFilterFactory extends AbstractGatewayFilterFactory<Object> {

    private static final String ACTOR_HEADER = "X-Twiggy-Actor-Id";
    private static final String GATEWAY_KEY_HEADER = "X-Twiggy-Gateway-Key";
    private static final String GENIE_KEY_HEADER = "X-Twiggy-Genie-Key";

    // Add trusted headers after the default filters remove client-supplied values.
    private static final int ORDER_AFTER_HEADER_REMOVAL = 100;

    private final String userKey;
    private final URI userDestination;
    private final String catalogueKey;
    private final URI catalogueDestination;
    private final String orderingKey;
    private final URI orderingDestination;
    private final byte[] genieKey;

    public ServiceIdentityGatewayFilterFactory(
            @Value("${twiggy.user.gateway-key}") String userKey,
            @Value("${twiggy.user.url}") URI userDestination,
            @Value("${twiggy.catalogue.gateway-key}") String catalogueKey,
            @Value("${twiggy.catalogue.url}") URI catalogueDestination,
            @Value("${twiggy.ordering.gateway-key}") String orderingKey,
            @Value("${twiggy.ordering.url}") URI orderingDestination,
            @Value("${twiggy.auth.jwt-secret}") String signingSecret) {
        super(Object.class);
        this.userKey = validateKey(userKey, "TWIGGY_USER_GATEWAY_KEY");
        this.userDestination = withDefaultHttpPort(userDestination);
        this.catalogueKey = validateKey(catalogueKey, "TWIGGY_CATALOGUE_GATEWAY_KEY");
        this.catalogueDestination = withDefaultHttpPort(catalogueDestination);
        this.orderingKey = validateKey(orderingKey, "TWIGGY_ORDERING_GATEWAY_KEY");
        this.orderingDestination = withDefaultHttpPort(orderingDestination);
        this.genieKey = groupChatKey(signingSecret);
        if (userKey.equals(catalogueKey) || userKey.equals(orderingKey) || catalogueKey.equals(orderingKey)) {
            throw new IllegalArgumentException("User, Catalogue and Ordering must have distinct Gateway keys");
        }
    }

    @Override
    public GatewayFilter apply(Object config) {
        return new OrderedGatewayFilter((exchange, chain) -> {
            Route route = exchange.getRequiredAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
            ServiceRoute serviceRoute = switch (route.getId()) {
                case "user-auth" -> ServiceRoute.USER_AUTH;
                case "user-profile", "user-account", "user-mcp-token", "user-chat-summaries", "user-chat-summary" ->
                        ServiceRoute.USER_ACCOUNT;
                case "catalogue-read" -> ServiceRoute.CATALOGUE;
                case "catalogue-signup-options" -> ServiceRoute.CATALOGUE_SIGNUP_OPTIONS;
                case "ordering-cart", "ordering-cart-item", "ordering-actions", "ordering-track", "ordering-recent",
                        "ordering-group-items", "ordering-group-invite", "ordering-group-chat",
                        "ordering-group-chat-genie" -> ServiceRoute.ORDERING;
                default -> null;
            };
            if (serviceRoute == null || !destination(serviceRoute).equals(route.getUri())) {
                return Mono.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
            }

            if (route.getId().equals("ordering-group-chat-genie") && !isGenie(exchange.getRequest().getHeaders())) {
                return Mono.error(new ResponseStatusException(HttpStatus.FORBIDDEN));
            }

            if (serviceRoute == ServiceRoute.USER_AUTH) {
                return chain.filter(forward(exchange, userKey, null, false));
            }
            if (serviceRoute == ServiceRoute.CATALOGUE_SIGNUP_OPTIONS) {
                return chain.filter(forward(exchange, catalogueKey, null, false));
            }

            return exchange.getPrincipal()
                    .ofType(AbstractOAuth2TokenAuthenticationToken.class)
                    .filter(authentication -> authentication.isAuthenticated())
                    .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.UNAUTHORIZED)))
                    .flatMap(authentication -> {
                        String subject = authentication.getName();
                        ServerWebExchange downstream = switch (serviceRoute) {
                            case USER_ACCOUNT -> forward(exchange, userKey, subject, false);
                            case CATALOGUE -> forward(exchange, catalogueKey, null, false);
                            case ORDERING -> forward(exchange, orderingKey, subject, true);
                            case USER_AUTH, CATALOGUE_SIGNUP_OPTIONS -> throw new IllegalStateException("Expected a protected route");
                        };
                        return chain.filter(downstream);
                    });
        }, ORDER_AFTER_HEADER_REMOVAL);
    }

    private URI destination(ServiceRoute route) {
        return switch (route) {
            case USER_AUTH, USER_ACCOUNT -> userDestination;
            case CATALOGUE, CATALOGUE_SIGNUP_OPTIONS -> catalogueDestination;
            case ORDERING -> orderingDestination;
        };
    }

    private static URI withDefaultHttpPort(URI destination) {
        // Spring Cloud Gateway adds the default port when constructing HTTP routes.
        if (destination.getPort() >= 0) {
            return destination;
        }
        return switch (destination.getScheme()) {
            case "http" -> UriComponentsBuilder.fromUri(destination).port(80).build(true).toUri();
            case "https" -> UriComponentsBuilder.fromUri(destination).port(443).build(true).toUri();
            default -> destination;
        };
    }

    private static ServerWebExchange forward(ServerWebExchange exchange, String key, String subject, boolean relayBearer) {
        var request = exchange.getRequest().mutate().headers(headers -> {
            headers.set(GATEWAY_KEY_HEADER, key);
            headers.remove(GENIE_KEY_HEADER);
            if (subject != null) {
                headers.set(ACTOR_HEADER, subject);
            }
            if (!relayBearer) {
                headers.remove(HttpHeaders.AUTHORIZATION);
            }
        }).build();
        return exchange.mutate().request(request).build();
    }

    private boolean isGenie(HttpHeaders headers) {
        var values = headers.get(GENIE_KEY_HEADER);
        return values != null && values.size() == 1 && MessageDigest.isEqual(
                genieKey, values.getFirst().getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] groupChatKey(String signingSecret) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(Base64.getDecoder().decode(signingSecret), "HmacSHA256"));
            // Keep the service credential separate from the JWT signing key itself.
            return Base64.getEncoder().encode(mac.doFinal("twiggy-group-chat-waiter-v1".getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException | IllegalArgumentException exception) {
            throw new IllegalArgumentException("Cannot initialize the Genie group chat credential", exception);
        }
    }

    private static String validateKey(String key, String envName) {
        String message = envName + " must be canonical Base64 for 32 bytes";
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(key);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(message);
        }
        if (keyBytes.length != 32 || !Base64.getEncoder().encodeToString(keyBytes).equals(key)) {
            throw new IllegalArgumentException(message);
        }
        return key;
    }

    private enum ServiceRoute {
        USER_AUTH, USER_ACCOUNT, CATALOGUE, CATALOGUE_SIGNUP_OPTIONS, ORDERING
    }
}
