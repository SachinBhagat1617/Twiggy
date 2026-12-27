package com.twiggy.catalogueService.repository;

import java.util.List;

import com.twiggy.catalogueService.model.Restaurant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface RestaurantRepository extends JpaRepository<Restaurant, String> {
    @Query("select distinct restaurant.city from Restaurant restaurant order by restaurant.city")
    List<String> findCities();
}
