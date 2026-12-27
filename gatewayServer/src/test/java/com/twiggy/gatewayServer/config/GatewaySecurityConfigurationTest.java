package com.twiggy.gatewayServer.config;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.security.Principal;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.config.EnableWebFlux;
import reactor.core.publisher.Mono;

@SpringJUnitConfig(GatewaySecurityConfigurationTest.TestConfig.class)
@TestPropertySource(properties = "twiggy.auth.jwt-secret=" + GatewaySecurityConfigurationTest.TEST_SIGNING_KEY)
class GatewaySecurityConfigurationTest {
    static final String TEST_SIGNING_KEY = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=";
    private static final String ACTOR = "d2ec0b45-1124-455e-8b14-88bb555b178e";
    private static final String PERSONAL_TOKEN = "twg_mcp_" + "s".repeat(43);
    private static final String SUMMARY = "/api/chat-summaries/a774cc02-5a4a-470b-a1be-c35bad1df76c";
    private static final List<ProfileRoute> PROFILE_ROUTES = List.of(
            new ProfileRoute(HttpMethod.PATCH, "/api/profile"),
            new ProfileRoute(HttpMethod.GET, "/api/chat-summaries"),
            new ProfileRoute(HttpMethod.PUT, SUMMARY),
            new ProfileRoute(HttpMethod.DELETE, SUMMARY));

    @Autowired
    private ApplicationContext context;

    private WebTestClient client;

    @BeforeEach
    void createClient() {
        client = WebTestClient.bindToApplicationContext(context).build();
    }

    @Test
    void profileRoutesAcceptPersonalTokensAndCommerceJwtForTheirOwner() {
        String commerceToken = jwt("twiggy-commerce");
        for (ProfileRoute route : PROFILE_ROUTES) {
            exchange(route.method(), route.path(), PERSONAL_TOKEN).expectStatus().isOk().expectBody(String.class).isEqualTo(ACTOR);
            exchange(route.method(), route.path(), commerceToken).expectStatus().isOk().expectBody(String.class).isEqualTo(ACTOR);
        }
    }

    @Test
    void evaluatorJwtCanReadProfileButCannotAccessProfileChangesOrPreferences() {
        String evaluatorToken = jwt("twiggy-mcp");
        exchange(HttpMethod.GET, "/api/profile", evaluatorToken).expectStatus().isOk().expectBody(String.class).isEqualTo(ACTOR);
        for (ProfileRoute route : PROFILE_ROUTES) {
            exchange(route.method(), route.path(), evaluatorToken).expectStatus().isUnauthorized();
        }
    }

    @Test
    void personalTokenDoesNotGrantAccountDeletionOrTokenIssuance() {
        exchange(HttpMethod.DELETE, "/api/account", PERSONAL_TOKEN).expectStatus().isUnauthorized();
        exchange(HttpMethod.POST, "/api/mcp-token", PERSONAL_TOKEN).expectStatus().isUnauthorized();
    }

    private WebTestClient.ResponseSpec exchange(HttpMethod method, String path, String token) {
        return client.method(method).uri(path).headers(headers -> headers.setBearerAuth(token)).exchange();
    }

    private static String jwt(String audience) {
        var key = new SecretKeySpec(Base64.getDecoder().decode(TEST_SIGNING_KEY), "HmacSHA256");
        var encoder = NimbusJwtEncoder.withSecretKey(key).algorithm(MacAlgorithm.HS256).build();
        var claims = JwtClaimsSet.builder()
                .issuer("twiggy-user")
                .audience(List.of(audience))
                .subject(ACTOR)
                .expiresAt(Instant.now().plusSeconds(60))
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    private record ProfileRoute(HttpMethod method, String path) {}

    @Configuration(proxyBeanMethods = false)
    @EnableWebFlux
    @Import({GatewaySecurityConfiguration.class, TestEndpoint.class})
    static class TestConfig {
        @Bean
        McpTokenAuthentication personalTokenAuthentication() {
            var authentication = mock(McpTokenAuthentication.class);
            when(authentication.supports(PERSONAL_TOKEN)).thenReturn(true);
            when(authentication.authenticate(PERSONAL_TOKEN)).thenReturn(
                    Mono.just(UsernamePasswordAuthenticationToken.authenticated(ACTOR, null, List.of())));
            return authentication;
        }
    }

    @RestController
    static class TestEndpoint {
        @RequestMapping({"/api/profile", "/api/chat-summaries", "/api/chat-summaries/{conversationId}",
                "/api/account", "/api/mcp-token"})
        String actor(Principal principal) {
            return principal.getName();
        }
    }
}
