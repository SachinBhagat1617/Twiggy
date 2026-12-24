package com.twiggy.catalogueService.model;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;

import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.NumericBooleanConverter;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "restaurants")
@Getter
public class Restaurant{

    @Id
    @Column(length = 32, nullable = false)
    private String id;

    @Column(length = 120, nullable = false)
    private String name;

    @Column(length = 120, nullable = false)
    private String city;

    @Column(length = 120, nullable = false)
    private String cuisine;

    @Column(length = 2000)
    private String description;

    @Column(name = "lat", precision = 9, scale = 6, nullable = false)
    private BigDecimal latitude;

    @Column(name = "lng", precision = 9, scale = 6, nullable = false)
    private BigDecimal longitude;

    @Column(precision = 2, scale = 1, nullable = false)
    private BigDecimal rating;

    @Column(name = "price_band", nullable = false)
    private int priceBand;

    @Column(name = "opens_at", nullable = false)
    private LocalTime opensAt;

    @Column(name = "closes_at", nullable = false)
    private LocalTime closesAt;

    @Convert(converter = NumericBooleanConverter.class)
    @Column(name = "is_open", nullable = false)
    private boolean open;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public Restaurant() {
        // Required by JPA.
    }
}