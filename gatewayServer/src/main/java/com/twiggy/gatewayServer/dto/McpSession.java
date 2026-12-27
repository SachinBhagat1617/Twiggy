package com.twiggy.gatewayServer.dto;

import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

public final class McpSession {
    private final UUID userId;
    private final Instant expiresAt;

    public McpSession(@JsonProperty("userId") UUID userId, @JsonProperty("expiresAt") Instant expiresAt) {
        this.userId = userId;
        this.expiresAt = expiresAt;
    }

    public UUID getUserId() {
        return userId;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}
