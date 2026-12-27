package com.twiggy.userService.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record InternalProfileResponse(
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
        boolean evaluator) {

    public InternalProfileResponse(ProfileResponse profile, boolean evaluator) {
        this(profile.userId(), profile.diet(), profile.allergens(), profile.city(), profile.budget(),
                profile.addressText(), profile.lat(), profile.lng(), profile.profileRevision(), profile.updatedAt(), evaluator);
    }
}
