package com.twiggy.catalogueService.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "allergens")
@Getter
public class Allergen {

    @Id
    @Column(length = 32, nullable = false)
    private String code;

    public Allergen() {
        // Required by JPA.
    }
}
