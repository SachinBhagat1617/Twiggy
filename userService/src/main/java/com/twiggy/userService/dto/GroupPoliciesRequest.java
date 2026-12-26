package com.twiggy.userService.dto;

import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record GroupPoliciesRequest(
        @NotNull UUID groupId,
        @NotEmpty @Size(max = 100) List<@NotNull UUID> memberUserIds) {
}
