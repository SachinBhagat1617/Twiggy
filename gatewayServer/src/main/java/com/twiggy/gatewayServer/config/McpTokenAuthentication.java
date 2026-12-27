package com.twiggy.gatewayServer.config;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

import com.twiggy.gatewayServer.dto.McpSession;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.reactive.ReactorLoadBalancerExchangeFilterFunction;
import org.springframework.core.codec.CodecException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;

@Component
class McpTokenAuthentication {
    private static final Pattern PERSONAL_TOKEN = Pattern.compile("twg_mcp_[A-Za-z0-9_-]{43}");

    private final WebClient userService;

    McpTokenAuthentication(@Value("${twiggy.user.url}") URI userUrl,
                           @Value("${twiggy.user.gateway-key}") String userGatewayKey,
                           ObjectProvider<ReactorLoadBalancerExchangeFilterFunction> loadBalancer) {
        var client = WebClient.builder().defaultHeader("X-Twiggy-Gateway-Key", userGatewayKey);
        if ("lb".equals(userUrl.getScheme())) {
            client.filter(loadBalancer.getObject());
            userUrl = UriComponentsBuilder.fromUri(userUrl).scheme("http").build().toUri();
        }
        this.userService = client.baseUrl(userUrl.toString()).build();
    }

    boolean supports(String token) {
        return PERSONAL_TOKEN.matcher(token).matches();
    }

    Mono<Authentication> authenticate(String token) {
        return userService.post()
                .uri("/internal/mcp-tokens/verify")
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve()
                .bodyToMono(McpSession.class)
                .timeout(Duration.ofSeconds(5))
                .onErrorMap(WebClientResponseException.Unauthorized.class,
                        ignored -> new InvalidBearerTokenException("Invalid or expired MCP token"))
                .onErrorMap(error -> error instanceof WebClientException || error instanceof CodecException
                                || error instanceof TimeoutException,
                        error -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                                "MCP token verification is unavailable", error))
                .filter(session -> session.getUserId() != null && session.getExpiresAt() != null
                        && session.getExpiresAt().isAfter(Instant.now()))
                .switchIfEmpty(Mono.error(new InvalidBearerTokenException("Invalid or expired MCP token")))
                .map(session -> {
                    String userId = session.getUserId().toString();
                    var principal = new DefaultOAuth2AuthenticatedPrincipal(userId, Map.of("sub", userId), List.of());
                    var accessToken = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,
                            token, null, session.getExpiresAt());
                    return new BearerTokenAuthentication(principal, accessToken, List.of());
                });
    }
}
