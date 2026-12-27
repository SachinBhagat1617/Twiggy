package com.twiggy.catalogueService.controller;

import com.twiggy.catalogueService.dto.CatalogueQuote;
import com.twiggy.catalogueService.dto.CatalogueQuote.RestaurantQuote;
import com.twiggy.catalogueService.service.CatalogueQuoteService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class CatalogueQuoteController {

    private final CatalogueQuoteService service;

    public CatalogueQuoteController(CatalogueQuoteService service) {
        this.service = service;
    }

    @GetMapping("/internal/catalogue/restaurants/{restaurantId}")
    public ResponseEntity<RestaurantQuote> restaurant(@PathVariable String restaurantId) {
        return service.restaurant(restaurantId)
                .map(result -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PostMapping("/internal/catalogue/quotes")
    public ResponseEntity<CatalogueQuote> quote(@Valid @RequestBody CatalogueQuote.Request request) {
        if ((request.lat() == null) != (request.lng() == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provide both latitude and longitude");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.quote(request));
    }
}
