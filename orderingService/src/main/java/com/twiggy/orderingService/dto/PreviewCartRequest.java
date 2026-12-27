package com.twiggy.orderingService.dto;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public final class PreviewCartRequest {
    private boolean allowOverBudget;
}
