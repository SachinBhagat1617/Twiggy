package com.twiggy.userService.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.hibernate.annotations.UpdateTimestamp;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Builder;

@Entity
@Table(name = "user_profiles")
public class UserProfile {

    @Id
    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private UserAccount account;

    @Column(name = "display_name", length = 80)
    private String displayName;

    @Column(length = 120, nullable = false)
    private String city;

    @Column(name = "address_text", length = 500)
    private String addressText;

    @Column(name = "lat", precision = 9, scale = 6)
    private BigDecimal latitude;

    @Column(name = "lng", precision = 9, scale = 6)
    private BigDecimal longitude;

    @Column(length = 16, nullable = false)
    private String diet;

    @Column(name = "default_budget_paise", nullable = false)
    private long defaultBudgetPaise;

    @Version
    @Column(nullable = false)
    private Long version;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @ElementCollection
    @CollectionTable(name = "profile_allergens", joinColumns = @JoinColumn(name = "user_id"))
    @Column(name = "allergen_code", length = 32, nullable = false)
    private Set<String> allergenCodes = new HashSet<>();

    protected UserProfile() {
    }

    @Builder
    private UserProfile(
            UserAccount account, String displayName, String city, String addressText, BigDecimal latitude, BigDecimal longitude,
            String diet, long defaultBudgetPaise, Set<String> allergenCodes) {
        this.account = Objects.requireNonNull(account);
        this.displayName = displayName;
        update(city, addressText, latitude, longitude, diet, defaultBudgetPaise, allergenCodes);
    }

    public void updateDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public void update(
            String city, String addressText, BigDecimal latitude, BigDecimal longitude,
            String diet, long defaultBudgetPaise, Set<String> allergenCodes) {
        this.city = Objects.requireNonNull(city);
        this.addressText = addressText;
        this.latitude = latitude;
        this.longitude = longitude;
        this.diet = Objects.requireNonNull(diet);
        this.defaultBudgetPaise = defaultBudgetPaise;
        if (!this.allergenCodes.equals(allergenCodes)) {
            this.allergenCodes.clear();
            this.allergenCodes.addAll(allergenCodes);
        }
    }

    public UUID getUserId() {
        return userId;
    }

    public UserAccount getAccount() {
        return account;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getCity() {
        return city;
    }

    public String getAddressText() {
        return addressText;
    }

    public BigDecimal getLatitude() {
        return latitude;
    }

    public BigDecimal getLongitude() {
        return longitude;
    }

    public String getDiet() {
        return diet;
    }

    public long getDefaultBudgetPaise() {
        return defaultBudgetPaise;
    }

    public Long getVersion() {
        return version;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Set<String> getAllergenCodes() {
        return Set.copyOf(allergenCodes);
    }
}
