package com.twiggy.orderingService.model;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "group_cart_invites")
@Getter
public class GroupCartInvite {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "group_cart_id", nullable = false, updatable = false)
    private UUID groupCartId;

    @Column(name = "token_digest", length = 64, nullable = false, unique = true, updatable = false)
    private String tokenDigest;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    protected GroupCartInvite() {
    }

    public GroupCartInvite(UUID groupCartId, String tokenDigest, Instant expiresAt) {
        this.groupCartId = groupCartId;
        this.tokenDigest = tokenDigest;
        this.expiresAt = expiresAt;
    }

    public boolean isActive(Instant now) {
        return revokedAt == null && now.isBefore(expiresAt);
    }
}
