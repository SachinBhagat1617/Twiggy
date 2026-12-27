package com.twiggy.orderingService.controller;

import static com.twiggy.orderingService.config.OrderingGatewayFilter.ACTOR_ATTRIBUTE;
import static com.twiggy.orderingService.config.OrderingGatewayFilter.BEARER_TOKEN_ATTRIBUTE;

import java.util.List;
import java.util.UUID;

import com.twiggy.orderingService.dto.GroupChatContext;
import com.twiggy.orderingService.dto.GroupChatMessageResponse;
import com.twiggy.orderingService.service.GroupChatService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/group-orders/{groupId}/chat")
public class GroupChatController {
    private static final String DISH_ID_PATTERN = "[A-Za-z0-9][A-Za-z0-9_-]{0,31}";

    @Getter
    @Setter
    public static class MemberMessage {
        @NotBlank
        @Size(max = 500)
        private String text;
    }

    @Getter
    @Setter
    public static class GenieReply {
        @NotBlank
        @Size(max = 1200)
        private String text;
        private UUID recipientId;
        @Pattern(regexp = DISH_ID_PATTERN)
        private String suggestedDishId;
        @Size(min = 1, max = 3)
        private List<@NotNull @Pattern(regexp = DISH_ID_PATTERN) String> suggestedDishIds;
    }

    private final GroupChatService chat;

    @GetMapping
    public ResponseEntity<List<GroupChatMessageResponse>> history(
            @PathVariable UUID groupId,
            @RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
            @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearer,
            @RequestParam(name = "after", required = false) @PositiveOrZero Long after) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(chat.history(groupId, actor, bearer, after));
    }

    @PostMapping
    public ResponseEntity<GroupChatMessageResponse> post(
            @PathVariable UUID groupId,
            @RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
            @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearer,
            @Valid @RequestBody MemberMessage message) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(chat.post(groupId, actor, bearer, message.getText()));
    }

    @GetMapping("/context")
    public ResponseEntity<GroupChatContext> context(
            @PathVariable UUID groupId,
            @RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
            @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearer) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(chat.context(groupId, actor, bearer));
    }

    @PostMapping("/{messageId}/reply")
    public ResponseEntity<GroupChatMessageResponse> reply(
            @PathVariable UUID groupId,
            @PathVariable @Positive long messageId,
            @RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
            @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearer,
            @Valid @RequestBody GenieReply message) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(chat.reply(groupId, actor, bearer, messageId, message.getText(), message.getRecipientId(),
                        message.getSuggestedDishId(), message.getSuggestedDishIds()));
    }
}
