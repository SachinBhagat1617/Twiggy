package com.twiggy.catalogueService.repository;

import com.twiggy.catalogueService.model.Allergen;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AllergenRepository extends JpaRepository<Allergen, String> {
}
