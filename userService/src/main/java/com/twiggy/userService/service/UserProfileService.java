package com.twiggy.userService.service;

import java.math.BigDecimal;
import java.util.Set;

import com.twiggy.userService.dto.ProfileRequest;
import com.twiggy.userService.model.UserAccount;
import com.twiggy.userService.model.UserProfile;
import com.twiggy.userService.repository.UserProfileRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class UserProfileService {

    private final UserProfileRepository profileRepository;

    void createProfile(UserAccount account, ProfileRequest request) {
        if ((request.getLat() == null) != (request.getLng() == null)) {
            throw new IllegalArgumentException("Provide both lat and lng or omit both");
        }

        Set<String> allergens = Set.copyOf(request.getAllergens());
        for (String code : allergens) {
            if (!code.equals(code.strip())) {
                throw new IllegalArgumentException("Allergen codes must not have leading or trailing spaces");
            }
        }

        profileRepository.save(UserProfile.builder()
                .account(account)
                .city(request.getCity().strip())
                .addressText(request.getAddressText())
                .latitude(request.getLat())
                .longitude(request.getLng())
                .diet(request.getDiet())
                .defaultBudgetPaise(toPaise(request.getBudget()))
                .allergenCodes(allergens)
                .build());
    }

    private static long toPaise(BigDecimal budget) {
        try {
            return budget.movePointRight(2).longValueExact();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("budget must be representable as whole paise", exception);
        }
    }
}
