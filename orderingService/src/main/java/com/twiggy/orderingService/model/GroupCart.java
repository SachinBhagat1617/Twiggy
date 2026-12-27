package com.twiggy.orderingService.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapKeyColumn;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "group_carts")
@Getter
public class GroupCart {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "host_user_id", nullable = false, updatable = false)
    private UUID hostUserId;

    @Column(name = "restaurant_id", length = 32, nullable = false, updatable = false)
    private String restaurantId;

    @Column(name = "delivery_city", length = 120, nullable = false, updatable = false)
    private String city;

    @Column(name = "delivery_address_text", length = 500, updatable = false)
    private String addressText;

    @Column(name = "delivery_lat", precision = 9, scale = 6, nullable = false, updatable = false)
    private BigDecimal lat;

    @Column(name = "delivery_lng", precision = 9, scale = 6, nullable = false, updatable = false)
    private BigDecimal lng;

    @Column(name = "budget_cap_paise", updatable = false)
    private Long budgetCapPaise;

    @Column(name = "max_eta_minutes", updatable = false)
    private Integer maxEtaMinutes;

    @Column(nullable = false)
    private long revision;

    @Column(length = 12, nullable = false)
    private String status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @ElementCollection
    @CollectionTable(name = "group_cart_members", joinColumns = @JoinColumn(name = "group_cart_id"))
    @MapKeyColumn(name = "user_id", nullable = false)
    @Column(name = "joined_at", nullable = false)
    private Map<UUID, Instant> members = new HashMap<>();

    @ElementCollection
    @CollectionTable(name = "group_cart_items", joinColumns = @JoinColumn(name = "group_cart_id"))
    private List<GroupCartItem> items = new ArrayList<>();

    protected GroupCart() {
    }

    public GroupCart(UUID hostUserId, String restaurantId, String city, String addressText, BigDecimal lat, BigDecimal lng,
                     Long budgetCapPaise, Integer maxEtaMinutes, Instant now) {
        this.hostUserId = hostUserId;
        this.restaurantId = restaurantId;
        this.city = city;
        this.addressText = addressText;
        this.lat = lat;
        this.lng = lng;
        this.budgetCapPaise = budgetCapPaise;
        this.maxEtaMinutes = maxEtaMinutes;
        this.status = "OPEN";
        this.createdAt = now;
        this.updatedAt = now;
        this.members.put(hostUserId, now);
    }

    public Map<UUID, Instant> getMembers() {
        return Map.copyOf(members);
    }

    public List<GroupCartItem> getItems() {
        return List.copyOf(items);
    }

    public boolean isOpen() {
        return "OPEN".equals(status);
    }

    public boolean hasMember(UUID userId) {
        return members.containsKey(userId);
    }

    public boolean addMember(UUID userId, Instant now) {
        requireOpen();
        if (members.putIfAbsent(userId, now) != null) {
            return false;
        }
        advanceRevision(now);
        return true;
    }

    public boolean setItem(UUID memberUserId, String dishId, int quantity, Instant now) {
        requireOpen();
        if (!hasMember(memberUserId) || quantity <= 0) {
            throw new IllegalArgumentException("A group item requires a member and a positive quantity");
        }
        GroupCartItem replacement = new GroupCartItem(memberUserId, dishId, quantity);
        for (int index = 0; index < items.size(); index++) {
            GroupCartItem item = items.get(index);
            if (item.matches(memberUserId, dishId)) {
                if (item.getQuantity() == quantity) {
                    return false;
                }
                items.set(index, replacement);
                advanceRevision(now);
                return true;
            }
        }
        items.add(replacement);
        advanceRevision(now);
        return true;
    }

    public boolean removeItem(UUID memberUserId, String dishId, Instant now) {
        requireOpen();
        if (!items.removeIf(item -> item.matches(memberUserId, dishId))) {
            return false;
        }
        advanceRevision(now);
        return true;
    }

    public void markOrdered(Instant now) {
        requireOpen();
        status = "ORDERED";
        updatedAt = now;
    }

    public GroupCart snapshot() {
        GroupCart copy = new GroupCart(hostUserId, restaurantId, city, addressText, lat, lng,
                budgetCapPaise, maxEtaMinutes, createdAt);
        copy.id = id;
        copy.revision = revision;
        copy.status = status;
        copy.updatedAt = updatedAt;
        copy.members.putAll(members);
        copy.items.addAll(items);
        return copy;
    }

    private void requireOpen() {
        if (!isOpen()) {
            throw new IllegalStateException("The group cart is already ordered");
        }
    }

    private void advanceRevision(Instant now) {
        revision++;
        updatedAt = now;
    }
}
