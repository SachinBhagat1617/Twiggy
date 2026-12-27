package com.twiggy.userService.controller;

import static com.twiggy.userService.config.UserIngressFilter.ACTOR_ATTRIBUTE;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.twiggy.userService.dto.ChatSummaryRequest;
import com.twiggy.userService.dto.ChatSummaryResponse;
import com.twiggy.userService.service.ChatSummaryService;
import com.twiggy.userService.service.ChatSummaryService.AccountUnavailableException;
import com.twiggy.userService.service.ChatSummaryService.SummaryRevisionConflictException;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping({"/api/chat-summaries", "/internal/profiles/me/chat-summaries"})
@RequiredArgsConstructor
public class ChatSummaryController {

    private final ChatSummaryService summaryService;

    @GetMapping
    public ResponseEntity<List<ChatSummaryResponse>> findRecent(
            @RequestAttribute(value = ACTOR_ATTRIBUTE, required = false) UUID actor, @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(summaryService.findRecent(owner(actor, jwt)));
    }

    @PutMapping("/{conversationId}")
    public ResponseEntity<ChatSummaryResponse> save(
            @RequestAttribute(value = ACTOR_ATTRIBUTE, required = false) UUID actor, @AuthenticationPrincipal Jwt jwt,
            @PathVariable("conversationId") UUID conversationId,
            @Valid @RequestBody ChatSummaryRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(summaryService.save(owner(actor, jwt), conversationId, request));
    }

    @DeleteMapping("/{conversationId}")
    public ResponseEntity<Void> delete(
            @RequestAttribute(value = ACTOR_ATTRIBUTE, required = false) UUID actor, @AuthenticationPrincipal Jwt jwt,
            @PathVariable("conversationId") UUID conversationId) {
        summaryService.delete(owner(actor, jwt), conversationId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private static UUID owner(UUID actor, Jwt jwt) {
        if (actor != null) {
            return actor;
        }
        if (jwt != null) {
            return UUID.fromString(jwt.getSubject());
        }
        throw new AccountUnavailableException();
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    ResponseEntity<Map<String, String>> invalidSummary() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_CHAT_SUMMARY", "Provide a valid chat summary request");
    }

    @ExceptionHandler(AccountUnavailableException.class)
    ResponseEntity<Map<String, String>> accountUnavailable() {
        return error(HttpStatus.UNAUTHORIZED, "ACCOUNT_UNAVAILABLE", "Account no longer exists");
    }

    @ExceptionHandler(SummaryRevisionConflictException.class)
    ResponseEntity<Map<String, String>> revisionConflict() {
        return error(HttpStatus.CONFLICT, "SUMMARY_REVISION_CONFLICT",
                "Use a newer revision or retry with the exact content saved for the current revision");
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(Map.of("code", code, "message", message));
    }
}
