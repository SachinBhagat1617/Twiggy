package com.twiggy.userService.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class UserProfileService {

    private static final int MAX_DISPLAY_NAME_LENGTH = 80;

    // Mean restaurant coordinates in each city of the organiser's dataset.
    private static final Map<String, DeliveryLocation> EVAL_LOCATIONS = Map.of(
            "bengaluru", new DeliveryLocation("12.968013", "77.587095"),
            "mumbai", new DeliveryLocation("19.058968", "72.878222"),
            "delhi", new DeliveryLocation("28.622484", "77.214566"),
            "hyderabad", new DeliveryLocation("17.389228", "78.480361"),
            "pune", new DeliveryLocation("18.511590", "73.874473"),
            "chennai", new DeliveryLocation("13.068929", "80.274671"));

    private final UserProfileRepository profileRepository;
    private final Validator validator;

    void createProfile(UserAccount account, ProfileRequest request, String displayName) {
        validateCoordinates(request);
        profileRepository.save(UserProfile.builder()
                .account(account)
                .displayName(normalizeDisplayName(displayName))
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
                .map(profile -> new InternalProfileResponse(toResponse(profile), isEvaluator(profile)));
    }

    @Transactional
    public ProfileResponse updateProfile(UUID userId, ProfilePatchRequest patch) {
        UserProfile profile = profileRepository.findById(userId)
                .orElseThrow(() -> new BadCredentialsException("Account no longer exists"));
        if (patch.getExpectedProfileRevision() != null
                && !patch.getExpectedProfileRevision().equals(profile.getVersion())) {
            throw new OptimisticLockingFailureException("The profile changed after the proposed update");
        }
        ProfileRequest updated = mergeProfile(profile, patch);
        var violations = validator.validate(updated);
        if (!violations.isEmpty()) {
            throw new ConstraintViolationException(violations);
        }
        validateCoordinates(updated);

        profile.update(updated.getCity().strip(), updated.getAddressText(), updated.getLat(), updated.getLng(),
                updated.getDiet(), toPaise(updated.getBudget()), collectAllergens(updated.getAllergens()));
        if (patch.hasDisplayName()) {
            profile.updateDisplayName(normalizeDisplayName(patch.getDisplayName()));
        }
        profileRepository.flush();

        return toResponse(profile);
    }

    private static ProfileResponse toResponse(UserProfile profile) {
        BigDecimal lat = profile.getLatitude();
        BigDecimal lng = profile.getLongitude();
        if (lat == null && lng == null && isEvaluator(profile)) {
            DeliveryLocation location = EVAL_LOCATIONS.get(profile.getCity().strip().toLowerCase(Locale.ROOT));
            if (location != null) {
                lat = location.lat;
                lng = location.lng;
            }
        }
        return new ProfileResponse(profile.getUserId(), profile.getDiet(),
                profile.getAllergenCodes().stream().sorted().toList(), profile.getCity(),
                BigDecimal.valueOf(profile.getDefaultBudgetPaise(), 2), profile.getAddressText(),
                lat, lng, profile.getVersion(), profile.getUpdatedAt(), profile.getDisplayName());
    }

    private static boolean isEvaluator(UserProfile profile) {
        return profile.getAccount().getAccountType() == UserAccount.AccountType.EVAL;
    }

    private static final class DeliveryLocation {
        private final BigDecimal lat;
        private final BigDecimal lng;

        DeliveryLocation(String lat, String lng) {
            this.lat = new BigDecimal(lat);
            this.lng = new BigDecimal(lng);
        }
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

    private static String normalizeDisplayName(String displayName) {
        if (displayName == null) {
            return null;
        }
        if (displayName.codePointCount(0, displayName.length()) > MAX_DISPLAY_NAME_LENGTH
                || displayName.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("displayName must be at most 80 characters and contain no control characters");
        }
        String trimmed = displayName.strip();
        return trimmed.isEmpty() ? null : trimmed;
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
