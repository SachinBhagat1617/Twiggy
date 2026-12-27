package com.twiggy.orderingService.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public final class ErrorResponse {
    private final String code;
    private final String message;
}
