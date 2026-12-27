package com.twiggy.orderingService.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.twiggy.orderingService.model.GroupChatMessage;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public final class GroupChatMessageResponse {
    private final long id;
    private final UUID senderId;
    private final String senderName;
    private final GroupChatMessage.Kind kind;
    private final String text;
    private final Instant createdAt;
    private final UUID recipientId;
    private final String suggestedDishId;
    private final List<String> suggestedDishIds;

    public static GroupChatMessageResponse from(GroupChatMessage message) {
        return new GroupChatMessageResponse(message.getId(), message.getSenderId(), message.getSenderName(),
                message.getKind(), message.getText(), message.getCreatedAt(), message.getRecipientId(),
                message.getSuggestedDishId(), message.getSuggestedDishIds());
    }
}
