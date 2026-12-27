package com.twiggy.catalogueService.repository;

import java.util.List;

import com.twiggy.catalogueService.model.Allergen;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface AllergenRepository extends JpaRepository<Allergen, String> {
    @Query("select allergen.code from Allergen allergen order by allergen.code")
    List<String> findCodes();
}
