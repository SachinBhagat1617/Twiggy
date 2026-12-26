package com.twiggy.userService.controller;

import java.util.Map;
import java.util.UUID;

import com.twiggy.userService.dto.InternalProfileResponse;
import com.twiggy.userService.dto.ProfilePatchRequest;
import com.twiggy.userService.dto.ProfileResponse;
import com.twiggy.userService.service.AccountAuthService;
import com.twiggy.userService.service.UserProfileService;
import jakarta.validation.ConstraintViolationException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class UserController {

    private final UserProfileService profileService;
    private final AccountAuthService accountService;

    @GetMapping("/api/profile")
    public ResponseEntity<ProfileResponse> getProfile(@AuthenticationPrincipal Jwt jwt) {
        ProfileResponse profile = profileService.findProfile(UUID.fromString(jwt.getSubject()))
                .orElseThrow(() -> new BadCredentialsException("Account no longer exists"));
        return profileResponse(profile);
    }

    @GetMapping("/internal/profiles/me")
    public ResponseEntity<InternalProfileResponse> getInternalProfile(@AuthenticationPrincipal Jwt jwt) {
        InternalProfileResponse profile = profileService.findInternalProfile(UUID.fromString(jwt.getSubject()))
                .orElseThrow(() -> new BadCredentialsException("Account no longer exists"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profile);
    }

    @PatchMapping("/api/profile")
    public ResponseEntity<ProfileResponse> updateProfile(
            @AuthenticationPrincipal Jwt jwt, @RequestBody ProfilePatchRequest request) {
        return profileResponse(profileService.updateProfile(UUID.fromString(jwt.getSubject()), request));
    }

    @DeleteMapping("/api/account")
    public ResponseEntity<Void> deleteAccount(@AuthenticationPrincipal Jwt jwt) {
        accountService.deleteAccount(UUID.fromString(jwt.getSubject()));
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler({ConstraintViolationException.class, HttpMessageNotReadableException.class})
    ResponseEntity<Map<String, String>> invalidProfile() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_PROFILE", "Provide valid profile fields");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalidProfile(IllegalArgumentException exception) {
        return error(HttpStatus.BAD_REQUEST, "INVALID_PROFILE", exception.getMessage());
    }

    @ExceptionHandler(BadCredentialsException.class)
    ResponseEntity<Map<String, String>> deletedAccount() {
        return error(HttpStatus.UNAUTHORIZED, "ACCOUNT_UNAVAILABLE", "Account no longer exists");
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<Map<String, String>> profileChanged() {
        return error(HttpStatus.CONFLICT, "PROFILE_CHANGED", "The profile changed. Retry with its latest values");
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(Map.of("code", code, "message", message));
    }

    private static ResponseEntity<ProfileResponse> profileResponse(ProfileResponse profile) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profile);
    }
}
