package com.twiggy.orderingService.model;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Getter
@Table(name = "group_chat_messages")
public class GroupChatMessage {
    public enum Kind { MEMBER, GENIE }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "group_cart_id", nullable = false, updatable = false)
    private UUID groupCartId;

    @Column(name = "sender_id", updatable = false)
    private UUID senderId;

    @Column(name = "sender_name", nullable = false, updatable = false, length = 80)
    private String senderName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 8)
    private Kind kind;

    @Column(nullable = false, updatable = false, length = 1200)
    private String text;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "reply_to_id", updatable = false)
    private Long replyToId;

    @Column(name = "recipient_id", updatable = false)
    private UUID recipientId;

    @Column(name = "suggested_dish_id", updatable = false, length = 32)
    private String suggestedDishId;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "suggested_dish_ids", updatable = false, columnDefinition = "varchar(32)[]")
    private String[] suggestedDishIds;

    protected GroupChatMessage() {
    }

    private GroupChatMessage(UUID groupCartId, UUID senderId, String senderName, Kind kind, String text,
                             Instant createdAt, Long replyToId, UUID recipientId, String suggestedDishId,
                             List<String> suggestedDishIds) {
        this.groupCartId = groupCartId;
        this.senderId = senderId;
        this.senderName = senderName;
        this.kind = kind;
        this.text = text;
        this.createdAt = createdAt;
        this.replyToId = replyToId;
        this.recipientId = recipientId;
        this.suggestedDishId = suggestedDishId;
        this.suggestedDishIds = suggestedDishIds == null ? null : suggestedDishIds.toArray(String[]::new);
    }

    public static GroupChatMessage member(UUID groupId, UUID actor, String name, String text, Instant createdAt) {
        return new GroupChatMessage(groupId, actor, name, Kind.MEMBER, text, createdAt, null, null, null, null);
    }

    public static GroupChatMessage genie(UUID groupId, long sourceId, String text, UUID recipientId,
                                         String suggestedDishId, List<String> suggestedDishIds, Instant createdAt) {
        return new GroupChatMessage(groupId, null, "Genie", Kind.GENIE, text, createdAt, sourceId, recipientId,
                suggestedDishId, suggestedDishIds);
    }

    public List<String> getSuggestedDishIds() {
        return suggestedDishIds == null ? null : List.of(suggestedDishIds);
    }
}
