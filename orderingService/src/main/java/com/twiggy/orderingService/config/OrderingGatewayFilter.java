package com.twiggy.orderingService.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

@Component
public class OrderingGatewayFilter extends OncePerRequestFilter {
    public static final String ACTOR_ATTRIBUTE = "twiggy.ordering.verifiedActor";
    public static final String BEARER_TOKEN_ATTRIBUTE = "twiggy.ordering.originalBearerToken";

    private static final String GATEWAY_KEY_HEADER = "X-Twiggy-Gateway-Key";
    private static final String ACTOR_HEADER = "X-Twiggy-Actor-Id";
    private static final Pattern BEARER_HEADER = Pattern.compile("Bearer ([A-Za-z0-9._~+/-]+=*)",
            Pattern.CASE_INSENSITIVE);

    private final byte[] gatewayKey;
    private final JsonMapper mapper;

    public OrderingGatewayFilter(@Value("${twiggy.ordering.gateway-key}") String gatewayKey, JsonMapper mapper) {
        this.gatewayKey = validateKey(gatewayKey);
        this.mapper = mapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        String suppliedKey = singleHeader(request, GATEWAY_KEY_HEADER);
        if (suppliedKey == null || !MessageDigest.isEqual(gatewayKey, suppliedKey.getBytes(StandardCharsets.US_ASCII))) {
            reject(response, HttpServletResponse.SC_FORBIDDEN, "GATEWAY_REQUIRED", "Ordering requires a gateway request");
            return;
        }

        UUID actor = canonicalActor(singleHeader(request, ACTOR_HEADER));
        if (actor == null) {
            reject(response, HttpServletResponse.SC_FORBIDDEN, "GATEWAY_REQUIRED", "Ordering requires a gateway request");
            return;
        }

        String authorization = singleHeader(request, HttpHeaders.AUTHORIZATION);
        var bearer = BEARER_HEADER.matcher(authorization == null ? "" : authorization);
        if (!bearer.matches()) {
            reject(response, HttpServletResponse.SC_UNAUTHORIZED, "INVALID_TOKEN", "A bearer token is required");
            return;
        }

        request.setAttribute(ACTOR_ATTRIBUTE, actor);
        request.setAttribute(BEARER_TOKEN_ATTRIBUTE, bearer.group(1));
        chain.doFilter(request, response);
    }

    private static byte[] validateKey(String key) {
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(key);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("TWIGGY_ORDERING_GATEWAY_KEY must be Base64-encoded");
        }
        if (decoded.length != 32 || !Base64.getEncoder().encodeToString(decoded).equals(key)) {
            throw new IllegalArgumentException("TWIGGY_ORDERING_GATEWAY_KEY must be the canonical Base64 form of 32 bytes");
        }
        return key.getBytes(StandardCharsets.US_ASCII);
    }

    private static String singleHeader(HttpServletRequest request, String name) {
        var values = request.getHeaders(name);
        if (!values.hasMoreElements()) {
            return null;
        }
        String value = values.nextElement();
        return values.hasMoreElements() ? null : value;
    }

    private static UUID canonicalActor(String value) {
        if (value == null) {
            return null;
        }
        try {
            UUID actor = UUID.fromString(value);
            return actor.toString().equals(value) ? actor : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private void reject(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), Map.of("code", code, "message", message));
    }
}
