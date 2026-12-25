package com.twiggy.catalogueService.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import com.twiggy.catalogueService.dto.MenuResponse;
import com.twiggy.catalogueService.model.Dish;
import com.twiggy.catalogueService.model.Restaurant;
import com.twiggy.catalogueService.repository.DishRepository;
import com.twiggy.catalogueService.repository.RestaurantRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CatalogueMenuService {

    private final RestaurantRepository restaurantRepository;
    private final DishRepository dishRepository;

    @Transactional(readOnly = true)
    public Optional<MenuResponse> getMenu(String restaurantId) {
        Optional<Restaurant> restaurantResult = restaurantRepository.findById(restaurantId);
        if (restaurantResult.isEmpty()) {
            return Optional.empty();
        }

        Restaurant restaurant = restaurantResult.get();
        List<MenuResponse.DishItem> dishes = dishRepository.findByRestaurantIdOrderByIdAsc(restaurantId)
                .stream()
                .map(this::toDishItem)
                .toList();

        MenuResponse menu = MenuResponse.builder()
                .restaurantId(restaurant.getId())
                .restaurantName(restaurant.getName())
                .open(restaurant.isOpen())
                .openHours(restaurant.getOpensAt() + "-" + restaurant.getClosesAt())
                .dishes(dishes)
                .build();

        return Optional.of(menu);
    }

    private MenuResponse.DishItem toDishItem(Dish dish) {
        return MenuResponse.DishItem.builder()
                .dishId(dish.getId())
                .name(dish.getName())
                .vegType(dish.getVegType())
                .jainFriendly(dish.isJainFriendly())
                .spiceLevel(dish.getSpiceLevel())
                .price(BigDecimal.valueOf(dish.getPricePaise(), 2))
                .prepMinutes(dish.getPrepMinutes())
                .rating(dish.getRating())
                .allergenCodes(dish.getAllergenCodes().stream().sorted().toList())
                .build();
    }
}
