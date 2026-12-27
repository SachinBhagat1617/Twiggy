package com.twiggy.orderingService.dto;

import java.math.BigDecimal;

import com.twiggy.orderingService.model.OrderItem;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public final class LineItemResponse {
    private final String dishId;
    private final String name;
    private final int quantity;
    private final BigDecimal unitPrice;
    private final BigDecimal total;

    static LineItemResponse from(OrderItem item) {
        BigDecimal unitPrice = BigDecimal.valueOf(item.getUnitPricePaise(), 2);
        return new LineItemResponse(item.getDishId(), item.getName(), item.getQuantity(), unitPrice,
                unitPrice.multiply(BigDecimal.valueOf(item.getQuantity())));
    }
}
