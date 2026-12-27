package com.twiggy.userService.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.twiggy.userService.dto.ChatPreferenceHint;
import com.twiggy.userService.dto.ChatSummaryRequest;
import com.twiggy.userService.dto.ChatSummaryResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
@RequiredArgsConstructor
public class ChatSummaryRepository {

    private static final TypeReference<List<ChatPreferenceHint>> PREFERENCE_HINTS_TYPE =
            new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final JsonMapper jsonMapper;

    public boolean lockAccountIfPresent(UUID userId) {
        return !jdbc.queryForList("SELECT id FROM users WHERE id = ? FOR KEY SHARE", UUID.class, userId).isEmpty();
    }

    public List<ChatSummaryResponse> findRecentByUser(UUID userId) {
        return jdbc.query("""
                SELECT conversation_id, summary_text, preference_hints_json, revision, created_at, updated_at
                FROM user_chat_summaries
                WHERE user_id = ?
                ORDER BY updated_at DESC, conversation_id
                LIMIT 20
                """, this::toSummary, userId);
    }

    public Optional<ChatSummaryResponse> findByConversation(UUID userId, UUID conversationId) {
        return jdbc.query("""
                SELECT conversation_id, summary_text, preference_hints_json, revision, created_at, updated_at
                FROM user_chat_summaries
                WHERE user_id = ? AND conversation_id = ?
                """, this::toSummary, userId, conversationId).stream().findFirst();
    }

    public Optional<ChatSummaryResponse> saveIfNewer(UUID userId, UUID conversationId, ChatSummaryRequest request) {
        return jdbc.query("""
                INSERT INTO user_chat_summaries AS saved
                    (user_id, conversation_id, summary_text, preference_hints_json, revision)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (user_id, conversation_id) DO UPDATE
                SET summary_text = EXCLUDED.summary_text,
                    preference_hints_json = EXCLUDED.preference_hints_json,
                    revision = EXCLUDED.revision,
                    updated_at = clock_timestamp()
                WHERE saved.revision < EXCLUDED.revision
                RETURNING conversation_id, summary_text, preference_hints_json, revision, created_at, updated_at
                """, this::toSummary, userId, conversationId, request.summaryText(),
                jsonMapper.writeValueAsString(request.preferenceHints()), request.revisionNumber())
                .stream().findFirst();
    }

    public void deleteByConversation(UUID userId, UUID conversationId) {
        jdbc.update("DELETE FROM user_chat_summaries WHERE user_id = ? AND conversation_id = ?",
                userId, conversationId);
    }

    private ChatSummaryResponse toSummary(ResultSet row, int rowNumber) throws SQLException {
        return new ChatSummaryResponse(
                row.getObject("conversation_id", UUID.class),
                row.getString("summary_text"),
                jsonMapper.readValue(row.getString("preference_hints_json"), PREFERENCE_HINTS_TYPE),
                row.getLong("revision"),
                row.getObject("created_at", OffsetDateTime.class).toInstant(),
                row.getObject("updated_at", OffsetDateTime.class).toInstant());
    }
}
