package com.twiggy.catalogueService.repository;

import com.twiggy.catalogueService.model.Restaurant;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RestaurantRepository extends JpaRepository<Restaurant, String> {
}
