package com.twiggy.catalogueService.model;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Set;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name="dishes")
@Getter
public class Dish {
    
    @Id
    @Column(length = 32, nullable = false)
    private String id;

    @Column(name = "restaurant_id", length = 32, nullable = false)
    private String restaurantId;

    @Column(length = 120, nullable = false)
    private String name;

    @Column(name = "veg_type", length = 8, nullable = false)
    private String vegType;

    @Column(name = "jain_friendly", nullable = false)
    private boolean jainFriendly;

    @Column(name = "spice_level", nullable = false)
    private short spiceLevel;

    @Column(name = "price_paise", nullable = false)
    private long pricePaise;

    @Column(name = "prep_minutes", nullable = false)
    private short prepMinutes;

    @Column(precision = 2, scale = 1, nullable = false)
    private BigDecimal rating;

    @ElementCollection
    @CollectionTable(name = "dish_allergens", joinColumns = @JoinColumn(name = "dish_id"))
    @Column(name = "allergen_code", length = 32, nullable = false)
    private Set<String> allergenCodes = new HashSet<>();

    public Dish() {
        
    }





}
