package com.twiggy.userService.service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.twiggy.userService.dto.GroupMemberPolicyResponse;
import com.twiggy.userService.model.UserProfile;
import com.twiggy.userService.repository.UserProfileRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class GroupPolicyService {

    private final UserProfileRepository profileRepository;

    @Transactional(readOnly = true)
    public Optional<List<GroupMemberPolicyResponse>> findPolicies(UUID actorId, List<UUID> memberUserIds) {
        List<UUID> requestedIds = memberUserIds.stream().distinct().toList();
        var profilesById = profileRepository.findGroupProfilesWithAllergens(actorId, requestedIds).stream()
                .collect(Collectors.toMap(UserProfile::getUserId, Function.identity()));

        if (profilesById.size() != requestedIds.size()) {
            return Optional.empty();
        }

        return Optional.of(requestedIds.stream()
                .map(profilesById::get)
                .map(GroupPolicyService::toPolicy)
                .toList());
    }

    private static GroupMemberPolicyResponse toPolicy(UserProfile profile) {
        return new GroupMemberPolicyResponse(
                profile.getUserId(),
                profile.getDisplayName(),
                profile.getDiet(),
                profile.getAllergenCodes().stream().sorted().toList(),
                profile.getVersion(),
                profile.getDefaultBudgetPaise());
    }
}
