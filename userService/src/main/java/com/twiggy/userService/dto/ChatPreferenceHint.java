package com.twiggy.userService.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ChatPreferenceHint(
        @NotBlank @Size(max = 64) String kind,
        @NotBlank @Size(max = 160) String value,
        @NotNull Source source) {

    public enum Source {
        EXPLICIT,
        INFERRED
    }
}
