package com.twiggy.userService.controller;

import java.util.Map;
import java.util.UUID;

import com.twiggy.userService.dto.GroupPoliciesRequest;
import com.twiggy.userService.service.GroupPolicyService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequiredArgsConstructor
public class GroupPolicyController {

    private final GroupPolicyService groupPolicyService;

    @PostMapping("/internal/profiles/group-policies")
    public ResponseEntity<?> getPolicies(
            @RequestHeader("X-Twiggy-Actor-Id") UUID actorId, @Valid @RequestBody GroupPoliciesRequest request) {
        var policies = groupPolicyService.findPolicies(actorId, request.memberUserIds());
        if (policies.isEmpty()) {
            return error(HttpStatus.NOT_FOUND, "PROFILE_NOT_FOUND", "The actor or a requested member profile was not found");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(policies.get());
    }

    @ExceptionHandler({
        MethodArgumentNotValidException.class,
        HttpMessageNotReadableException.class,
        MissingRequestHeaderException.class,
        MethodArgumentTypeMismatchException.class
    })
    ResponseEntity<Map<String, String>> invalidRequest() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_GROUP_POLICY_REQUEST",
                "Provide a valid actor ID, groupId, and between 1 and 100 memberUserIds");
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(Map.of("code", code, "message", message));
    }
}
