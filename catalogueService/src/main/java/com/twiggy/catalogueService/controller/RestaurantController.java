package com.twiggy.catalogueService.controller;

import java.util.Map;

import com.twiggy.catalogueService.dto.RestaurantSearchRequest;
import com.twiggy.catalogueService.service.CatalogueMenuService;
import com.twiggy.catalogueService.service.CatalogueSearchService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/restaurants")
@RequiredArgsConstructor
public class RestaurantController {

    private final CatalogueMenuService menuService;
    private final CatalogueSearchService searchService;

    @GetMapping
    public ResponseEntity<?> searchRestaurants(@Valid @ModelAttribute RestaurantSearchRequest request) {
        try {
            return ResponseEntity.ok(searchService.search(request));
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of(
                    "code", "INVALID_SEARCH_FILTER",
                    "message", exception.getMessage()));
        }
    }

    @GetMapping("/{restaurantId}/menu")
    public ResponseEntity<?> getMenu(@PathVariable("restaurantId") String restaurantId) {
        var menu = menuService.getMenu(restaurantId);
        if (menu.isPresent()) {
            return ResponseEntity.ok(menu.get());
        }

        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                "code", "RESTAURANT_NOT_FOUND",
                "message", "Restaurant not found"));
    }
}
