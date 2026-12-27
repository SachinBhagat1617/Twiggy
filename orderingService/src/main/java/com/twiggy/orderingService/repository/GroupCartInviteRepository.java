package com.twiggy.orderingService.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.twiggy.orderingService.model.GroupCartInvite;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupCartInviteRepository extends JpaRepository<GroupCartInvite, UUID> {
    Optional<GroupCartInvite> findByTokenDigest(String tokenDigest);

    @Query("select invite.groupCartId from GroupCartInvite invite where invite.tokenDigest = :tokenDigest")
    Optional<UUID> findGroupCartIdByTokenDigest(@Param("tokenDigest") String tokenDigest);

    @Modifying
    @Query("""
            update GroupCartInvite invite set invite.revokedAt = :now
            where invite.groupCartId = :groupCartId and invite.revokedAt is null
            """)
    void revokeAll(@Param("groupCartId") UUID groupCartId, @Param("now") Instant now);
}
