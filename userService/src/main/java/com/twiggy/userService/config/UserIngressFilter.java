package com.twiggy.userService.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

public class UserIngressFilter extends OncePerRequestFilter {
    public static final String ACTOR_ATTRIBUTE = "twiggy.user.verifiedActor";

    private static final String ACTOR_HEADER = "X-Twiggy-Actor-Id";

    private final String keyHeader;
    private final byte[] expectedKey;
    private final RequestMatcher actorRequired;
    private final JsonMapper mapper;

    UserIngressFilter(String keyHeader, byte[] keyBytes, RequestMatcher actorRequired, JsonMapper mapper) {
        this.keyHeader = keyHeader;
        this.expectedKey = Base64.getEncoder().encode(keyBytes);
        this.actorRequired = actorRequired;
        this.mapper = mapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String suppliedKey = singleHeader(request, keyHeader);
        if (suppliedKey == null || !MessageDigest.isEqual(expectedKey, suppliedKey.getBytes(StandardCharsets.US_ASCII))) {
            reject(response);
            return;
        }

        if (actorRequired.matches(request)) {
            UUID actor = canonicalActor(singleHeader(request, ACTOR_HEADER));
            if (actor == null) {
                reject(response);
                return;
            }
            request.setAttribute(ACTOR_ATTRIBUTE, actor);
        }

        chain.doFilter(request, response);
    }

    static UUID canonicalActor(String value) {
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

    private static String singleHeader(HttpServletRequest request, String name) {
        var values = request.getHeaders(name);
        if (!values.hasMoreElements()) {
            return null;
        }
        String value = values.nextElement();
        return values.hasMoreElements() ? null : value;
    }

    private void reject(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        mapper.writeValue(response.getOutputStream(), Map.of(
                "code", "SERVICE_ACCESS_DENIED", "message", "A trusted caller is required"));
    }
}
