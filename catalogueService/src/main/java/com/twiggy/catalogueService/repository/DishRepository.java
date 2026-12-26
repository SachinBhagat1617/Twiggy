package com.twiggy.catalogueService.repository;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

import com.twiggy.catalogueService.model.Dish;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DishRepository extends JpaRepository<Dish, String> {

    @EntityGraph(attributePaths = "allergenCodes")
    List<Dish> findByRestaurantIdOrderByIdAsc(String restaurantId);

    @EntityGraph(attributePaths = "allergenCodes")
    List<Dish> findByIdIn(Collection<String> dishIds);

    @EntityGraph(attributePaths = "allergenCodes")
    @Query("""
            select dish
            from Dish dish
            join Restaurant restaurant on restaurant.id = dish.restaurantId
            where restaurant.open = true
              and (:city is null or lower(restaurant.city) = :city)
              and (:cuisine is null or lower(restaurant.cuisine) = :cuisine)
              and (:maxPricePaise is null or dish.pricePaise <= :maxPricePaise)
              and (:minRestaurantRating is null or restaurant.rating >= :minRestaurantRating)
              and (:minSpice is null or dish.spiceLevel >= :minSpice)
              and (:vegType is null or dish.vegType = :vegType)
              and (:diet is null or :diet = 'nonveg'
                   or (:diet = 'veg' and dish.vegType = 'veg')
                   or (:diet = 'jain' and dish.vegType = 'veg' and dish.jainFriendly = true)
                   or (:diet = 'eggetarian' and dish.vegType in ('veg', 'egg')))
            order by restaurant.rating desc, restaurant.id, dish.pricePaise, dish.id
            """)
    List<Dish> findSearchCandidates(
            @Param("city") String city,
            @Param("cuisine") String cuisine,
            @Param("maxPricePaise") Long maxPricePaise,
            @Param("minRestaurantRating") BigDecimal minRestaurantRating,
            @Param("minSpice") Short minSpice,
            @Param("vegType") String vegType,
            @Param("diet") String diet);
}
