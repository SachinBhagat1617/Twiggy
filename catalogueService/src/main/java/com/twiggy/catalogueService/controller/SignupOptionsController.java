package com.twiggy.catalogueService.controller;

import java.util.List;

import com.twiggy.catalogueService.repository.AllergenRepository;
import com.twiggy.catalogueService.repository.RestaurantRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class SignupOptionsController {
    private final RestaurantRepository restaurants;
    private final AllergenRepository allergens;

    @GetMapping("/api/signup/options")
    public SignupOptions signupOptions() {
        return new SignupOptions(restaurants.findCities(), allergens.findCodes());
    }

    public record SignupOptions(List<String> cities, List<String> allergens) {
    }
}
