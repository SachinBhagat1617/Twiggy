package com.twiggy.userService.controller;

import static com.twiggy.userService.config.UserIngressFilter.ACTOR_ATTRIBUTE;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;

import com.twiggy.userService.service.McpTokenService;
import com.twiggy.userService.service.McpTokenService.IssuedToken;
import com.twiggy.userService.service.McpTokenService.TokenIdentity;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequiredArgsConstructor
public class McpTokenController {

    private static final String TOKEN_PATH = "/api/mcp-token";
    private static final String EXPIRY_REQUEST_MESSAGE = "Provide exactly one of durationDays or an ISO instant expiresAt";

    private final McpTokenService tokens;

    @GetMapping(TOKEN_PATH)
    public ResponseEntity<Map<String, String>> getTokenStatus(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor) {
        Instant expiry = tokens.findActiveExpiry(actor);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Collections.singletonMap("expiresAt", expiry == null ? null : expiry.toString()));
    }

    @PostMapping(TOKEN_PATH)
    public ResponseEntity<Map<String, String>> createToken(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                                           @RequestBody JsonNode request) {
        IssuedToken issued = issue(actor, request);
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(Map.of("token", issued.getToken(), "expiresAt", issued.getExpiresAt().toString()));
    }

    @DeleteMapping(TOKEN_PATH)
    public ResponseEntity<Void> revokeToken(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor) {
        tokens.revoke(actor);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/internal/mcp-tokens/verify")
    public ResponseEntity<Map<String, String>> verifyToken(@AuthenticationPrincipal TokenIdentity token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("userId", token.getUserId().toString(), "expiresAt", token.getExpiresAt().toString()));
    }

    private IssuedToken issue(UUID actor, JsonNode request) {
        if (request.isObject() && request.size() == 1) {
            JsonNode duration = request.get("durationDays");
            if (duration != null && duration.isIntegralNumber() && duration.canConvertToInt()) {
                return tokens.issue(actor, duration.intValue(), null);
            }
            JsonNode expiry = request.get("expiresAt");
            if (expiry != null && expiry.isString()) {
                return tokens.issue(actor, null, Instant.parse(expiry.stringValue()));
            }
        }
        throw new IllegalArgumentException(EXPIRY_REQUEST_MESSAGE);
    }

    @ExceptionHandler({DateTimeParseException.class, HttpMessageNotReadableException.class})
    ResponseEntity<Map<String, String>> malformedRequest() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_MCP_TOKEN_EXPIRY", EXPIRY_REQUEST_MESSAGE);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalidExpiry(IllegalArgumentException exception) {
        return error(HttpStatus.BAD_REQUEST, "INVALID_MCP_TOKEN_EXPIRY", exception.getMessage());
    }

    @ExceptionHandler(BadCredentialsException.class)
    ResponseEntity<Map<String, String>> accountUnavailable() {
        return error(HttpStatus.UNAUTHORIZED, "ACCOUNT_UNAVAILABLE", "Account no longer exists");
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<Map<String, String>> registeredAccountRequired() {
        return error(HttpStatus.FORBIDDEN, "REGISTERED_ACCOUNT_REQUIRED", "A registered account is required");
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(Map.of("code", code, "message", message));
    }
}
