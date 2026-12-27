package com.twiggy.userService.dto;

import java.util.List;
import java.util.UUID;

public record GroupMemberPolicyResponse(
        UUID userId,
        String displayName,
        String diet,
        List<String> allergens,
        long profileRevision,
        long budgetPaise) {
}
