package com.twiggy.orderingService.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.twiggy.orderingService.model.GroupChatMessage;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GroupChatMessageRepository extends JpaRepository<GroupChatMessage, Long> {
    List<GroupChatMessage> findTop50ByGroupCartIdOrderByIdDesc(UUID groupCartId);

    List<GroupChatMessage> findTop50ByGroupCartIdAndIdGreaterThanOrderByIdAsc(UUID groupCartId, long id);

    Optional<GroupChatMessage> findByGroupCartIdAndId(UUID groupCartId, long id);

    Optional<GroupChatMessage> findByGroupCartIdAndReplyToId(UUID groupCartId, long replyToId);
}
