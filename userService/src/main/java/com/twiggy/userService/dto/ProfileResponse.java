package com.twiggy.userService.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ProfileResponse(
        UUID userId,
        String diet,
        List<String> allergens,
        String city,
        BigDecimal budget,
        String addressText,
        BigDecimal lat,
        BigDecimal lng,
        long profileRevision,
        Instant updatedAt,
        String displayName) {
}
