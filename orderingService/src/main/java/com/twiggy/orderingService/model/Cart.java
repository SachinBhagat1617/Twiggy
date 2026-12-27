package com.twiggy.orderingService.model;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapKeyColumn;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "carts")
@Getter
public class Cart {
    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, unique = true, updatable = false)
    private UUID userId;

    @Column(name = "restaurant_id", length = 32)
    private String restaurantId;

    @Column(nullable = false)
    private long revision;

    @Column(name = "budget_cap_paise")
    private Long budgetCapPaise;

    @Column(name = "max_eta_minutes")
    private Integer maxEtaMinutes;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @ElementCollection
    @CollectionTable(name = "cart_allergen_exclusions", joinColumns = @JoinColumn(name = "cart_id"))
    @Column(name = "allergen_code", length = 32, nullable = false)
    private Set<String> excludeAllergens = new HashSet<>();

    @ElementCollection
    @CollectionTable(name = "cart_items", joinColumns = @JoinColumn(name = "cart_id"))
    @MapKeyColumn(name = "dish_id", length = 32, nullable = false)
    @Column(name = "quantity", nullable = false)
    private Map<String, Integer> items = new HashMap<>();

    protected Cart() {
    }

    public Cart(UUID id, UUID userId, String restaurantId, long revision, Long budgetCapPaise,
                Integer maxEtaMinutes, Set<String> excludeAllergens, Map<String, Integer> items) {
        this.id = id;
        this.userId = userId;
        this.restaurantId = restaurantId;
        this.revision = revision;
        this.budgetCapPaise = budgetCapPaise;
        this.maxEtaMinutes = maxEtaMinutes;
        this.excludeAllergens.addAll(Set.copyOf(excludeAllergens));
        this.items.putAll(Map.copyOf(items));
    }

    public Set<String> getExcludeAllergens() {
        return Set.copyOf(excludeAllergens);
    }

    public Map<String, Integer> getItems() {
        return Map.copyOf(items);
    }

    public boolean hasSameContentsAs(Cart other) {
        return Objects.equals(restaurantId, other.restaurantId)
                && Objects.equals(budgetCapPaise, other.budgetCapPaise)
                && Objects.equals(maxEtaMinutes, other.maxEtaMinutes)
                && excludeAllergens.equals(other.excludeAllergens)
                && items.equals(other.items);
    }

    public void updateFrom(Cart changes, Instant now) {
        restaurantId = changes.restaurantId;
        revision = changes.revision;
        budgetCapPaise = changes.budgetCapPaise;
        maxEtaMinutes = changes.maxEtaMinutes;
        updatedAt = now;
        if (!excludeAllergens.equals(changes.excludeAllergens)) {
            excludeAllergens.clear();
            excludeAllergens.addAll(changes.excludeAllergens);
        }
        if (!items.equals(changes.items)) {
            items.clear();
            items.putAll(changes.items);
        }
    }

    public void clearAfterOrder(Instant now) {
        restaurantId = null;
        revision++;
        budgetCapPaise = null;
        maxEtaMinutes = null;
        updatedAt = now;
        excludeAllergens.clear();
        items.clear();
    }

    public Cart snapshot() {
        return new Cart(id, userId, restaurantId, revision, budgetCapPaise, maxEtaMinutes, excludeAllergens, items);
    }
}
