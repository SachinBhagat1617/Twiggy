package com.twiggy.gatewayServer.config;

import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.ReactiveAuthenticationManager;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtReactiveAuthenticationManager;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.web.server.savedrequest.NoOpServerRequestCache;
import org.springframework.security.web.server.util.matcher.AndServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.NegatedServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import reactor.core.publisher.Mono;

@Configuration(proxyBeanMethods = false)
@EnableWebFluxSecurity
public class GatewaySecurityConfiguration {

    private static final String COMMERCE_AUDIENCE = "twiggy-commerce";
    private static final String MCP_AUDIENCE = "twiggy-mcp";
    private static final String RECENT_ORDERS_PATH = "/api/orders/recent";

    @Bean
    @Order(1)
    SecurityWebFilterChain publicEndpoints(ServerHttpSecurity http) {
        return stateless(http)
                .securityMatcher(ServerWebExchangeMatchers.matchers(
                        ServerWebExchangeMatchers.pathMatchers(HttpMethod.POST,
                                "/api/auth/signup", "/api/auth/login", "/api/eval/token"),
                        ServerWebExchangeMatchers.pathMatchers(HttpMethod.GET,
                                "/group-orders.html", "/group-orders.css", "/group-orders.js", "/api/signup/options")))
                .authorizeExchange(exchanges -> exchanges.anyExchange().permitAll())
                .build();
    }

    @Bean
    @Order(2)
    SecurityWebFilterChain profileEndpoints(ServerHttpSecurity http,
            @Qualifier("commerceJwtDecoder") ReactiveJwtDecoder decoder,
            McpTokenAuthentication mcpTokenAuthentication) {
        return personalOrJwt(stateless(http), decoder, mcpTokenAuthentication)
                .securityMatcher(ServerWebExchangeMatchers.matchers(
                        ServerWebExchangeMatchers.pathMatchers(HttpMethod.PATCH, "/api/profile"),
                        ServerWebExchangeMatchers.pathMatchers(HttpMethod.GET, "/api/chat-summaries"),
                        ServerWebExchangeMatchers.pathMatchers(HttpMethod.PUT, "/api/chat-summaries/{conversationId}"),
                        ServerWebExchangeMatchers.pathMatchers(HttpMethod.DELETE, "/api/chat-summaries/{conversationId}")))
                .authorizeExchange(exchanges -> exchanges.anyExchange().authenticated())
                .build();
    }

    @Bean
    @Order(3)
    SecurityWebFilterChain mcpEndpoints(ServerHttpSecurity http,
            @Qualifier("mcpJwtDecoder") ReactiveJwtDecoder decoder,
            McpTokenAuthentication mcpTokenAuthentication) {
        return personalOrJwt(stateless(http), decoder, mcpTokenAuthentication)
                .securityMatcher(ServerWebExchangeMatchers.matchers(
                        ServerWebExchangeMatchers.pathMatchers(HttpMethod.GET, "/api/profile", "/api/restaurants",
                                "/api/restaurants/{restaurantId}/menu", "/api/cart", "/api/mcp/session"),
                        new AndServerWebExchangeMatcher(
                                ServerWebExchangeMatchers.pathMatchers(HttpMethod.GET, "/api/orders/{orderId}"),
                                new NegatedServerWebExchangeMatcher(
                                        ServerWebExchangeMatchers.pathMatchers(HttpMethod.GET, RECENT_ORDERS_PATH))),
                        ServerWebExchangeMatchers.pathMatchers(HttpMethod.PATCH, "/api/cart", "/api/cart/items/{dishId}"),
                        ServerWebExchangeMatchers.pathMatchers(HttpMethod.DELETE, "/api/cart/items/{dishId}"),
                        ServerWebExchangeMatchers.pathMatchers(HttpMethod.POST, "/api/cart/items", "/api/cart/swap",
                                "/api/cart/preview", "/api/orders", "/api/orders/{orderId}/cancel")))
                .authorizeExchange(exchanges -> exchanges.anyExchange().authenticated())
                .build();
    }

    @Bean
    @Order(4)
    SecurityWebFilterChain commerceEndpoints(ServerHttpSecurity http,
            @Qualifier("commerceJwtDecoder") ReactiveJwtDecoder decoder) {
        return stateless(http)
                .authorizeExchange(exchanges -> exchanges
                        .pathMatchers(HttpMethod.GET, "/api/group-orders/{groupId}", "/api/mcp-token", "/api/orders",
                                "/api/group-orders/{groupId}/chat", "/api/group-orders/{groupId}/chat/context", RECENT_ORDERS_PATH)
                        .authenticated()
                        .pathMatchers(HttpMethod.DELETE, "/api/account", "/api/mcp-token", "/api/cart",
                                "/api/group-orders/{groupId}/items/{dishId}", "/api/group-orders/{groupId}/invite")
                        .authenticated()
                        .pathMatchers(HttpMethod.PUT, "/api/group-orders/{groupId}/items/{dishId}").authenticated()
                        .pathMatchers(HttpMethod.POST, "/api/group-orders", "/api/mcp-token",
                                "/api/group-orders/join", "/api/group-orders/{groupId}/preview",
                                "/api/group-orders/{groupId}/chat", "/api/group-orders/{groupId}/chat/{messageId}/reply",
                                "/api/orders/{orderId}/demo/advance").authenticated()
                        .anyExchange().denyAll())
                .oauth2ResourceServer(resource -> resource.jwt(jwt -> jwt.jwtDecoder(decoder)))
                .build();
    }

    private static ServerHttpSecurity personalOrJwt(ServerHttpSecurity http, ReactiveJwtDecoder decoder,
                                                    McpTokenAuthentication mcpTokenAuthentication) {
        var jwtAuthentication = new JwtReactiveAuthenticationManager(decoder);
        ReactiveAuthenticationManager authenticationManager = authentication -> {
            if (authentication instanceof BearerTokenAuthenticationToken bearer
                    && mcpTokenAuthentication.supports(bearer.getToken())) {
                return mcpTokenAuthentication.authenticate(bearer.getToken());
            }
            return jwtAuthentication.authenticate(authentication);
        };
        return http.oauth2ResourceServer(resource -> resource.authenticationManagerResolver(
                exchange -> Mono.just(authenticationManager)));
    }

    @Bean
    ReactiveJwtDecoder commerceJwtDecoder(@Value("${twiggy.auth.jwt-secret}") String secret) {
        return jwtDecoder(secret, new JwtAudienceValidator(COMMERCE_AUDIENCE));
    }

    @Bean
    ReactiveJwtDecoder mcpJwtDecoder(@Value("${twiggy.auth.jwt-secret}") String secret) {
        return jwtDecoder(secret, new JwtClaimValidator<List<String>>(JwtClaimNames.AUD, audiences ->
                audiences != null && (audiences.contains(COMMERCE_AUDIENCE) || audiences.contains(MCP_AUDIENCE))));
    }

    private static ReactiveJwtDecoder jwtDecoder(String secret, OAuth2TokenValidator<Jwt> audienceValidator) {
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(secret);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("TWIGGY_JWT_SECRET must be Base64-encoded");
        }
        if (keyBytes.length < 32) {
            throw new IllegalArgumentException("TWIGGY_JWT_SECRET must decode to at least 32 bytes");
        }

        var key = new SecretKeySpec(keyBytes, "HmacSHA256");
        var decoder = NimbusReactiveJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        var timestamps = new JwtTimestampValidator(Duration.ZERO);
        timestamps.setAllowEmptyExpiryClaim(false);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                timestamps,
                new JwtIssuerValidator("twiggy-user"),
                audienceValidator,
                new JwtClaimValidator<>(JwtClaimNames.SUB, GatewaySecurityConfiguration::isCanonicalUserId)));
        return decoder;
    }

    private static ServerHttpSecurity stateless(ServerHttpSecurity http) {
        return http
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .requestCache(cache -> cache.requestCache(NoOpServerRequestCache.getInstance()))
                .csrf(ServerHttpSecurity.CsrfSpec::disable);
    }

    private static boolean isCanonicalUserId(String subject) {
        if (subject == null) {
            return false;
        }
        try {
            return UUID.fromString(subject).toString().equals(subject);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }
}
