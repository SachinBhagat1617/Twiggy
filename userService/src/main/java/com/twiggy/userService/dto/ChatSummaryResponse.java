package com.twiggy.userService.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ChatSummaryResponse(
        UUID conversationId,
        String summaryText,
        List<ChatPreferenceHint> preferenceHints,
        long revision,
        Instant createdAt,
        Instant updatedAt) {
}
