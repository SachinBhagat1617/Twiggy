package com.twiggy.orderingService.dto;

import com.twiggy.orderingService.service.OrderTimeline.Status;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class AdvanceDemoDeliveryRequest {
    @NotBlank
    @Pattern(regexp = "PLACED|ACCEPTED|PREPARING|OUT_FOR_DELIVERY|DELIVERED|CANCELLED")
    private String expectedStatus;

    public Status status() {
        return Status.valueOf(expectedStatus);
    }
}
