package com.twiggy.userService.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.twiggy.userService.model.UserProfile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserProfileRepository extends JpaRepository<UserProfile, UUID> {

    @Query("""
            select profile from UserProfile profile
            join fetch profile.account
            left join fetch profile.allergenCodes
            where profile.userId = :userId
            """)
    Optional<UserProfile> findProfileWithAllergens(@Param("userId") UUID userId);

    @Query("""
            select profile from UserProfile profile
            left join fetch profile.allergenCodes
            where profile.userId in :memberUserIds
              and exists (select actor.userId from UserProfile actor where actor.userId = :actorId)
            """)
    List<UserProfile> findGroupProfilesWithAllergens(
            @Param("actorId") UUID actorId, @Param("memberUserIds") List<UUID> memberUserIds);
}
