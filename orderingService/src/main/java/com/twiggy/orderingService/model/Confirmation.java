package com.twiggy.orderingService.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.AttributeOverride;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "checkout_confirmations")
@Getter
public class Confirmation {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "cart_id", updatable = false)
    private UUID cartId;

    @Column(name = "group_cart_id", updatable = false)
    private UUID groupCartId;

    @Column(name = "member_profile_versions_json", columnDefinition = "text", updatable = false)
    private String memberProfileVersions;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "cart_revision", nullable = false, updatable = false)
    private long cartRevision;

    @Column(name = "profile_revision", nullable = false, updatable = false)
    private long profileRevision;

    @Column(name = "quoted_total_paise", nullable = false, updatable = false)
    private long totalPaise;

    @Column(name = "quoted_eta_minutes", nullable = false, updatable = false)
    private int etaMinutes;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(length = 16, nullable = false, updatable = false)
    private String stage;

    @Column(length = 12, nullable = false)
    private String state;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    @Column(name = "prior_confirmation_id", unique = true, updatable = false)
    private UUID priorConfirmationId;

    @ElementCollection
    @CollectionTable(name = "checkout_confirmation_items", joinColumns = @JoinColumn(name = "confirmation_id"))
    @AttributeOverride(name = "name", column = @Column(name = "dish_name", length = 120))
    private List<OrderItem> items = new ArrayList<>();

    protected Confirmation() {
    }

    public Confirmation(UUID cartId, UUID userId, long cartRevision, long profileRevision, long totalPaise,
                        int etaMinutes, Instant createdAt, Instant expiresAt, UUID priorConfirmationId, List<OrderItem> items) {
        this(cartId, null, userId, cartRevision, profileRevision, totalPaise, etaMinutes, createdAt, expiresAt,
                priorConfirmationId, null, items);
    }

    public Confirmation(UUID cartId, UUID groupCartId, UUID userId, long cartRevision, long profileRevision,
                        long totalPaise, int etaMinutes, Instant createdAt, Instant expiresAt, UUID priorConfirmationId,
                        String memberProfileVersions, List<OrderItem> items) {
        this.cartId = cartId;
        this.groupCartId = groupCartId;
        this.memberProfileVersions = memberProfileVersions;
        this.userId = userId;
        this.cartRevision = cartRevision;
        this.profileRevision = profileRevision;
        this.totalPaise = totalPaise;
        this.etaMinutes = etaMinutes;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
        this.priorConfirmationId = priorConfirmationId;
        this.stage = priorConfirmationId == null ? "INITIAL" : "SECOND_APPROVAL";
        this.state = "ACTIVE";
        this.items.addAll(items);
    }

    public boolean isSecondApproval() {
        return "SECOND_APPROVAL".equals(stage);
    }

    public List<OrderItem> getItems() {
        return List.copyOf(items);
    }

    public boolean matchesItems(List<OrderItem> currentItems) {
        if (items.size() != currentItems.size()) {
            return false;
        }
        var byDishId = Comparator.comparing(OrderItem::getDishId);
        List<OrderItem> quoted = items.stream().sorted(byDishId).toList();
        List<OrderItem> current = currentItems.stream().sorted(byDishId).toList();
        for (int index = 0; index < quoted.size(); index++) {
            if (!quoted.get(index).matchesQuote(current.get(index))) {
                return false;
            }
        }
        return true;
    }

    public void changeState(String nextState, Instant now) {
        if (!"ACTIVE".equals(state)) {
            throw new IllegalStateException("Expected an active confirmation");
        }
        state = nextState;
        consumedAt = "CONSUMED".equals(nextState) ? now : null;
    }
}
