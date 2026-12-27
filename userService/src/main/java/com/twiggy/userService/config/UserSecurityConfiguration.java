package com.twiggy.userService.config;

import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import com.twiggy.userService.service.McpTokenService;
import com.twiggy.userService.service.UserTokenIssuer;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
public class UserSecurityConfiguration {

    private static final String GATEWAY_KEY_HEADER = "X-Twiggy-Gateway-Key";
    private static final String UPSTREAM_KEY_HEADER = "X-Twiggy-Ordering-Key";
    private static final String CHAT_SUMMARIES_PATH = "/internal/profiles/me/chat-summaries";
    private static final String CHAT_SUMMARY_PATH = CHAT_SUMMARIES_PATH + "/{conversationId}";
    private static final String GROUP_POLICIES_PATH = "/internal/profiles/group-policies";

    @Bean
    @Order(1)
    SecurityFilterChain gatewaySecurity(HttpSecurity http, IngressKeys keys, JsonMapper mapper) throws Exception {
        var paths = PathPatternRequestMatcher.withDefaults();
        var accountRoutes = new OrRequestMatcher(
                paths.matcher(HttpMethod.GET, "/api/profile"),
                paths.matcher(HttpMethod.PATCH, "/api/profile"),
                paths.matcher(HttpMethod.DELETE, "/api/account"),
                paths.matcher(HttpMethod.GET, "/api/mcp-token"),
                paths.matcher(HttpMethod.POST, "/api/mcp-token"),
                paths.matcher(HttpMethod.DELETE, "/api/mcp-token"),
                paths.matcher(HttpMethod.GET, "/api/chat-summaries"),
                paths.matcher(HttpMethod.PUT, "/api/chat-summaries/{conversationId}"),
                paths.matcher(HttpMethod.DELETE, "/api/chat-summaries/{conversationId}"));
        var publicRoutes = new OrRequestMatcher(
                accountRoutes,
                paths.matcher(HttpMethod.POST, "/api/auth/signup"),
                paths.matcher(HttpMethod.POST, "/api/auth/login"),
                paths.matcher(HttpMethod.POST, "/api/eval/token"));

        return http
                .securityMatcher(publicRoutes)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .addFilterBefore(new UserIngressFilter(GATEWAY_KEY_HEADER, keys.gateway(), accountRoutes, mapper),
                        BearerTokenAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain internalMcpTokenSecurity(HttpSecurity http, IngressKeys keys, JsonMapper mapper,
                                                McpTokenService tokens)
            throws Exception {
        var route = PathPatternRequestMatcher.withDefaults()
                .matcher(HttpMethod.POST, "/internal/mcp-tokens/verify");
        return internalSecurity(http, route, GATEWAY_KEY_HEADER, keys.gateway(), mapper, mcpTokenAuthentication(tokens));
    }

    @Bean
    @Order(3)
    SecurityFilterChain internalProfileSecurity(HttpSecurity http, SecretKey key, IngressKeys keys, JsonMapper mapper,
                                                McpTokenService tokens)
            throws Exception {
        var route = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/internal/profiles/me");
        AuthenticationManager jwtManager = jwtAuthentication(key, UserTokenIssuer.MCP_AUDIENCE);
        AuthenticationManager mcpManager = mcpTokenAuthentication(tokens);
        return internalSecurity(http, route, UPSTREAM_KEY_HEADER, keys.upstream(), mapper, authentication -> {
            var bearer = (BearerTokenAuthenticationToken) authentication;
            return bearer.getToken().startsWith(McpTokenService.TOKEN_PREFIX)
                    ? mcpManager.authenticate(bearer)
                    : jwtManager.authenticate(bearer);
        });
    }

    @Bean
    @Order(4)
    SecurityFilterChain internalCommerceSecurity(HttpSecurity http, SecretKey key, IngressKeys keys, JsonMapper mapper)
            throws Exception {
        var paths = PathPatternRequestMatcher.withDefaults();
        var routes = new OrRequestMatcher(
                paths.matcher(HttpMethod.GET, CHAT_SUMMARIES_PATH),
                paths.matcher(HttpMethod.PUT, CHAT_SUMMARY_PATH),
                paths.matcher(HttpMethod.DELETE, CHAT_SUMMARY_PATH),
                paths.matcher(HttpMethod.POST, GROUP_POLICIES_PATH));
        return internalSecurity(http, routes, UPSTREAM_KEY_HEADER, keys.upstream(), mapper,
                jwtAuthentication(key, UserTokenIssuer.COMMERCE_AUDIENCE));
    }

    private static SecurityFilterChain internalSecurity(HttpSecurity http, RequestMatcher routes, String header,
                                                        byte[] key, JsonMapper mapper, AuthenticationManager manager)
            throws Exception {
        return http
                .securityMatcher(routes)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .addFilterBefore(new UserIngressFilter(header, key, request -> false, mapper),
                        BearerTokenAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .exceptionHandling(errors -> errors.authenticationEntryPoint(new BearerTokenAuthenticationEntryPoint()))
                .oauth2ResourceServer(resource -> resource.authenticationManagerResolver(request -> manager))
                .build();
    }

    private static AuthenticationManager jwtAuthentication(SecretKey signingKey, String audience) {
        JwtDecoder decoder = userJwtDecoder(signingKey, new DelegatingOAuth2TokenValidator<>(
                new JwtIssuerValidator(UserTokenIssuer.ISSUER), new JwtAudienceValidator(audience)));
        return new JwtAuthenticationProvider(decoder)::authenticate;
    }

    private static AuthenticationManager mcpTokenAuthentication(McpTokenService tokens) {
        return authentication -> {
            var bearer = (BearerTokenAuthenticationToken) authentication;
            var identity = tokens.authenticate(bearer.getToken());
            return new PreAuthenticatedAuthenticationToken(identity, null, List.of());
        };
    }

    @Bean
    @Order(5)
    SecurityFilterChain denyUnlistedRoutes(HttpSecurity http) throws Exception {
        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .anyRequest().denyAll())
                .build();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SecretKey jwtSigningKey(@Value("${twiggy.auth.jwt-secret}") String secret) {
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(secret);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("TWIGGY_JWT_SECRET must be Base64-encoded");
        }
        if (keyBytes.length < 32) {
            throw new IllegalArgumentException("TWIGGY_JWT_SECRET must decode to at least 32 bytes");
        }

        return new SecretKeySpec(keyBytes, "HmacSHA256");
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey key) {
        return NimbusJwtEncoder.withSecretKey(key).algorithm(MacAlgorithm.HS256).build();
    }

    private static JwtDecoder userJwtDecoder(SecretKey key, OAuth2TokenValidator<Jwt> tokenPurpose) {
        var decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        var timestamps = new JwtTimestampValidator(Duration.ZERO);
        timestamps.setAllowEmptyExpiryClaim(false);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                timestamps,
                new JwtClaimValidator<String>(JwtClaimNames.SUB, subject -> UserIngressFilter.canonicalActor(subject) != null),
                tokenPurpose));
        return decoder;
    }

    @Bean
    IngressKeys userIngressKeys(
            @Value("${twiggy.auth.gateway-key}") String gateway,
            @Value("${twiggy.auth.ordering-upstream-key}") String upstream,
            SecretKey signingKey) {
        byte[] gatewayBytes = decodeIngressKey(gateway, "TWIGGY_USER_GATEWAY_KEY");
        byte[] upstreamBytes = decodeIngressKey(upstream, "TWIGGY_ORDERING_UPSTREAM_KEY");
        byte[] signingBytes = signingKey.getEncoded();
        if (MessageDigest.isEqual(gatewayBytes, upstreamBytes)
                || MessageDigest.isEqual(gatewayBytes, signingBytes)
                || MessageDigest.isEqual(upstreamBytes, signingBytes)) {
            throw new IllegalArgumentException("User gateway, Ordering upstream, and JWT signing keys must be distinct");
        }
        return new IngressKeys(gatewayBytes, upstreamBytes);
    }

    private static byte[] decodeIngressKey(String configuredKey, String setting) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(configuredKey);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(setting + " must be Base64-encoded");
        }
        if (bytes.length != 32 || !Base64.getEncoder().encodeToString(bytes).equals(configuredKey)) {
            throw new IllegalArgumentException(setting + " must be the canonical Base64 form of 32 bytes");
        }
        return bytes;
    }

    private record IngressKeys(byte[] gateway, byte[] upstream) {}
}
