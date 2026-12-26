package com.twiggy.userService.dto;

import java.math.BigDecimal;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ChatSummaryRequest(
        @NotBlank @Size(max = 2000) String summaryText,
        @NotNull @Size(max = 20) List<@NotNull @Valid ChatPreferenceHint> preferenceHints,
        @NotNull @DecimalMin("0") @DecimalMax("9223372036854775807")
        @Digits(integer = 19, fraction = 0) BigDecimal revision) {

    public long revisionNumber() {
        return revision.longValueExact();
    }
}
