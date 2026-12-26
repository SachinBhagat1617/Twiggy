package com.twiggy.orderingService.config;

import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import javax.crypto.spec.SecretKeySpec;

import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
public class OrderingSecurityConfiguration {

    @Bean
    SecurityFilterChain orderingSecurity(HttpSecurity http) throws Exception {
        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/cart", "/api/orders/{orderId}").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/cart/items", "/api/cart/swap", "/api/cart/preview",
                                "/api/orders", "/api/orders/{orderId}/cancel").authenticated()
                        .requestMatchers(HttpMethod.PATCH, "/api/cart", "/api/cart/items/{dishId}").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/cart/items/{dishId}").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(resource -> resource.jwt(Customizer.withDefaults()))
                .build();
    }

    @Bean
    JwtDecoder orderingJwtDecoder(@Value("${twiggy.auth.jwt-secret}") String secret) {
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(secret);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("TWIGGY_JWT_SECRET must be Base64-encoded", exception);
        }
        if (keyBytes.length < 32) {
            throw new IllegalArgumentException("TWIGGY_JWT_SECRET must decode to at least 32 bytes");
        }

        var key = new SecretKeySpec(keyBytes, "HmacSHA256");
        var decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        var timestamps = new JwtTimestampValidator(Duration.ZERO);
        timestamps.setAllowEmptyExpiryClaim(false);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                timestamps,
                new JwtIssuerValidator("twiggy-user"),
                new JwtClaimValidator<List<String>>(JwtClaimNames.AUD, OrderingSecurityConfiguration::hasOrderAudience),
                new JwtClaimValidator<>(JwtClaimNames.SUB, OrderingSecurityConfiguration::isCanonicalUserId)));
        return decoder;
    }

    private static boolean hasOrderAudience(List<String> audience) {
        return audience != null && (audience.contains("twiggy-commerce") || audience.contains("twiggy-mcp"));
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
