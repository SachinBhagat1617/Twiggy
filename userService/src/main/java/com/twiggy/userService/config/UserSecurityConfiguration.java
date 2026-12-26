package com.twiggy.userService.config;

import java.time.Duration;
import java.util.Base64;
import java.util.UUID;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import com.twiggy.userService.service.UserTokenIssuer;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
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
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;

@Configuration(proxyBeanMethods = false)
public class UserSecurityConfiguration {

    private static final String[] PUBLIC_AUTH_PATHS = {
        "/api/auth/signup", "/api/auth/login", "/api/eval/token"
    };
    private static final String CHAT_SUMMARIES_PATH = "/internal/profiles/me/chat-summaries";
    private static final String CHAT_SUMMARY_PATH = CHAT_SUMMARIES_PATH + "/{conversationId}";

    @Bean
    @Order(1)
    SecurityFilterChain accountSecurity(HttpSecurity http) throws Exception {
        var paths = PathPatternRequestMatcher.withDefaults();
        var protectedRoutes = new OrRequestMatcher(
                paths.matcher(HttpMethod.GET, "/api/profile"),
                paths.matcher(HttpMethod.PATCH, "/api/profile"),
                paths.matcher(HttpMethod.DELETE, "/api/account"),
                paths.matcher(HttpMethod.GET, CHAT_SUMMARIES_PATH),
                paths.matcher(HttpMethod.PUT, CHAT_SUMMARY_PATH),
                paths.matcher(HttpMethod.DELETE, CHAT_SUMMARY_PATH));

        return http
                .securityMatcher(protectedRoutes)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .exceptionHandling(errors -> errors.authenticationEntryPoint(new BearerTokenAuthenticationEntryPoint()))
                .oauth2ResourceServer(resource -> resource.jwt(Customizer.withDefaults()))
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain mcpAuthenticationSecurity(HttpSecurity http, SecretKey key) throws Exception {
        JwtDecoder decoder = userJwtDecoder(key, new DelegatingOAuth2TokenValidator<>(
                new JwtIssuerValidator(UserTokenIssuer.ISSUER),
                new JwtAudienceValidator(UserTokenIssuer.MCP_AUDIENCE)));
        var route = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/internal/profiles/me");

        return http
                .securityMatcher(route)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .exceptionHandling(errors -> errors.authenticationEntryPoint(new BearerTokenAuthenticationEntryPoint()))
                .oauth2ResourceServer(resource -> resource.jwt(jwt -> jwt.decoder(decoder)))
                .build();
    }

    @Bean
    @Order(3)
    SecurityFilterChain userSecurity(HttpSecurity http) throws Exception {
        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.ignoringRequestMatchers(PUBLIC_AUTH_PATHS))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.POST, PUBLIC_AUTH_PATHS).permitAll()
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

    @Bean
    JwtDecoder jwtDecoder(SecretKey key) {
        return userJwtDecoder(key, new DelegatingOAuth2TokenValidator<>(
                new JwtIssuerValidator(UserTokenIssuer.ISSUER),
                new JwtAudienceValidator(UserTokenIssuer.COMMERCE_AUDIENCE)));
    }

    private static JwtDecoder userJwtDecoder(SecretKey key, OAuth2TokenValidator<Jwt> tokenPurpose) {
        var decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        var timestamps = new JwtTimestampValidator(Duration.ZERO);
        timestamps.setAllowEmptyExpiryClaim(false);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                timestamps,
                new JwtClaimValidator<>(JwtClaimNames.SUB, UserSecurityConfiguration::isCanonicalUserId),
                tokenPurpose));
        return decoder;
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
