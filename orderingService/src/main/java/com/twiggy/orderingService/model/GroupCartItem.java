package com.twiggy.orderingService.model;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Embeddable
@Getter
@AllArgsConstructor
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GroupCartItem {
    @Column(name = "member_user_id", nullable = false)
    private UUID memberUserId;

    @Column(name = "dish_id", length = 32, nullable = false)
    private String dishId;

    @Column(nullable = false)
    private int quantity;

    boolean matches(UUID member, String dish) {
        return memberUserId.equals(member) && dishId.equals(dish);
    }
}
