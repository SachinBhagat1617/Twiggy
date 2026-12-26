package com.twiggy.userService.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.twiggy.userService.dto.InternalProfileResponse;
import com.twiggy.userService.dto.ProfilePatchRequest;
import com.twiggy.userService.dto.ProfileRequest;
import com.twiggy.userService.dto.ProfileResponse;
import com.twiggy.userService.model.UserAccount;
import com.twiggy.userService.model.UserProfile;
import com.twiggy.userService.repository.UserProfileRepository;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class UserProfileService {

    private final UserProfileRepository profileRepository;
    private final Validator validator;

    void createProfile(UserAccount account, ProfileRequest request) {
        validateCoordinates(request);
        profileRepository.save(UserProfile.builder()
                .account(account)
                .city(request.getCity().strip())
                .addressText(request.getAddressText())
                .latitude(request.getLat())
                .longitude(request.getLng())
                .diet(request.getDiet())
                .defaultBudgetPaise(toPaise(request.getBudget()))
                .allergenCodes(collectAllergens(request.getAllergens()))
                .build());
    }

    @Transactional(readOnly = true)
    public Optional<ProfileResponse> findProfile(UUID userId) {
        return profileRepository.findProfileWithAllergens(userId).map(UserProfileService::toResponse);
    }

    @Transactional(readOnly = true)
    public Optional<InternalProfileResponse> findInternalProfile(UUID userId) {
        return profileRepository.findProfileWithAllergens(userId)
                .map(profile -> new InternalProfileResponse(toResponse(profile),
                        profile.getAccount().getAccountType() == UserAccount.AccountType.EVAL));
    }

    @Transactional
    public ProfileResponse updateProfile(UUID userId, ProfilePatchRequest patch) {
        UserProfile profile = profileRepository.findById(userId)
                .orElseThrow(() -> new BadCredentialsException("Account no longer exists"));
        ProfileRequest updated = mergeProfile(profile, patch);
        var violations = validator.validate(updated);
        if (!violations.isEmpty()) {
            throw new ConstraintViolationException(violations);
        }
        validateCoordinates(updated);

        profile.update(updated.getCity().strip(), updated.getAddressText(), updated.getLat(), updated.getLng(),
                updated.getDiet(), toPaise(updated.getBudget()), collectAllergens(updated.getAllergens()));
        profileRepository.flush();

        return toResponse(profile);
    }

    private static ProfileResponse toResponse(UserProfile profile) {
        return new ProfileResponse(profile.getUserId(), profile.getDiet(),
                profile.getAllergenCodes().stream().sorted().toList(), profile.getCity(),
                BigDecimal.valueOf(profile.getDefaultBudgetPaise(), 2), profile.getAddressText(),
                profile.getLatitude(), profile.getLongitude(), profile.getVersion(), profile.getUpdatedAt());
    }

    private static ProfileRequest mergeProfile(UserProfile profile, ProfilePatchRequest patch) {
        ProfileRequest updated = new ProfileRequest();
        updated.setDiet(Objects.requireNonNullElse(patch.getDiet(), profile.getDiet()));
        updated.setAllergens(Objects.requireNonNullElse(patch.getAllergens(), List.copyOf(profile.getAllergenCodes())));
        updated.setCity(Objects.requireNonNullElse(patch.getCity(), profile.getCity()));
        updated.setBudget(Objects.requireNonNullElse(patch.getBudget(),
                BigDecimal.valueOf(profile.getDefaultBudgetPaise(), 2)));
        updated.setAddressText(patch.hasAddressText() ? patch.getAddressText() : profile.getAddressText());

        if (patch.hasLat() != patch.hasLng()) {
            throw new IllegalArgumentException("Provide both lat and lng or omit both");
        }
        if (patch.hasLat()) {
            updated.setLat(patch.getLat());
            updated.setLng(patch.getLng());
        } else if (profile.getCity().equals(updated.getCity().strip())
                && Objects.equals(profile.getAddressText(), updated.getAddressText())) {
            updated.setLat(profile.getLatitude());
            updated.setLng(profile.getLongitude());
        }
        return updated;
    }

    private static void validateCoordinates(ProfileRequest profile) {
        if ((profile.getLat() == null) != (profile.getLng() == null)) {
            throw new IllegalArgumentException("Provide values for both lat and lng or set both to null");
        }
    }

    private static Set<String> collectAllergens(List<String> codes) {
        Set<String> allergens = Set.copyOf(codes);
        for (String code : allergens) {
            if (!code.equals(code.strip())) {
                throw new IllegalArgumentException("Allergen codes must not have leading or trailing spaces");
            }
        }
        return allergens;
    }

    private static long toPaise(BigDecimal budget) {
        try {
            return budget.movePointRight(2).longValueExact();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("budget must be representable as whole paise", exception);
        }
    }
}
