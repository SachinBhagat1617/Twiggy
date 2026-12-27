package com.twiggy.orderingService.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class JoinGroupOrderRequest {
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{43}")
    private String inviteToken;
}
