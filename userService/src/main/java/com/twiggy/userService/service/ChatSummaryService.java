package com.twiggy.userService.service;

import java.util.List;
import java.util.UUID;

import com.twiggy.userService.dto.ChatSummaryRequest;
import com.twiggy.userService.dto.ChatSummaryResponse;
import com.twiggy.userService.repository.ChatSummaryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ChatSummaryService {

    private final ChatSummaryRepository repository;

    @Transactional
    public List<ChatSummaryResponse> findRecent(UUID userId) {
        requireAccount(userId);
        return repository.findRecentByUser(userId);
    }

    @Transactional
    public ChatSummaryResponse save(UUID userId, UUID conversationId, ChatSummaryRequest request) {
        requireAccount(userId);
        return repository.saveIfNewer(userId, conversationId, request)
                // PostgreSQL holds the conflicting row lock while we check for an identical retry.
                .orElseGet(() -> repository.findByConversation(userId, conversationId)
                        .filter(saved -> saved.revision() == request.revisionNumber()
                                && saved.summaryText().equals(request.summaryText())
                                && saved.preferenceHints().equals(request.preferenceHints()))
                        .orElseThrow(SummaryRevisionConflictException::new));
    }

    @Transactional
    public void delete(UUID userId, UUID conversationId) {
        requireAccount(userId);
        repository.deleteByConversation(userId, conversationId);
    }

    private void requireAccount(UUID userId) {
        if (!repository.lockAccountIfPresent(userId)) {
            throw new AccountUnavailableException();
        }
    }

    public static class AccountUnavailableException extends RuntimeException {
    }

    public static class SummaryRevisionConflictException extends RuntimeException {
    }
}
