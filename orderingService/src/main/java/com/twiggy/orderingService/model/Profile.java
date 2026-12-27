package com.twiggy.orderingService.model;

import java.math.BigDecimal;
import java.util.Set;

import lombok.Getter;

@Getter
public final class Profile {
    private final long revision;
    private final String city;
    private final String addressText;
    private final BigDecimal lat;
    private final BigDecimal lng;
    private final String diet;
    private final Set<String> allergens;
    private final long budgetPaise;
    private final boolean registered;

    public Profile(long revision, String city, String addressText, BigDecimal lat, BigDecimal lng,
                   String diet, Set<String> allergens, long budgetPaise) {
        this(revision, city, addressText, lat, lng, diet, allergens, budgetPaise, false);
    }

    public Profile(long revision, String city, String addressText, BigDecimal lat, BigDecimal lng,
                   String diet, Set<String> allergens, long budgetPaise, boolean registered) {
        this.revision = revision;
        this.city = city;
        this.addressText = addressText;
        this.lat = lat;
        this.lng = lng;
        this.diet = diet;
        this.allergens = Set.copyOf(allergens);
        this.budgetPaise = budgetPaise;
        this.registered = registered;
    }
}
