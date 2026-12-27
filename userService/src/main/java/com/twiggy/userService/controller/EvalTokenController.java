package com.twiggy.userService.controller;

import java.util.Map;

import com.twiggy.userService.dto.EvalTokenRequest;
import com.twiggy.userService.dto.TokenResponse;
import com.twiggy.userService.service.EvalTokenService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class EvalTokenController {

    private final EvalTokenService evalTokenService;

    @PostMapping("/api/eval/token")
    public ResponseEntity<TokenResponse> createToken(@Valid @RequestBody EvalTokenRequest request) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(evalTokenService.createToken(request));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, String>> invalidProfile() {
        return invalidProfile("Provide a valid diet, allergens, city, and budget");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> invalidProfile(IllegalArgumentException exception) {
        return invalidProfile(exception.getMessage());
    }

    private static ResponseEntity<Map<String, String>> invalidProfile(String message) {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_PROFILE", "message", message));
    }
}
