package com.twiggy.orderingService.controller;

import static com.twiggy.orderingService.config.OrderingGatewayFilter.ACTOR_ATTRIBUTE;
import static com.twiggy.orderingService.config.OrderingGatewayFilter.BEARER_TOKEN_ATTRIBUTE;

import java.util.UUID;

import com.twiggy.orderingService.dto.CreateGroupOrderRequest;
import com.twiggy.orderingService.dto.GroupOrderResponse;
import com.twiggy.orderingService.dto.JoinGroupOrderRequest;
import com.twiggy.orderingService.dto.UpdateCartItemQuantityRequest;
import com.twiggy.orderingService.service.CheckoutService;
import com.twiggy.orderingService.service.GroupCartService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/group-orders")
@RequiredArgsConstructor
public class GroupOrderController {
    private final GroupCartService groups;
    private final CheckoutService checkout;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public GroupOrderResponse.Invite create(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                           @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearer,
                                           @Valid @RequestBody CreateGroupOrderRequest request) {
        var invite = groups.create(actor, bearer, request.getRestaurantId(), request.budgetCapPaise(), request.getMaxEtaMinutes());
        return new GroupOrderResponse.Invite(GroupOrderResponse.from(invite.getView(), actor), invite.getToken(), invite.getExpiresAt());
    }

    @PostMapping("/join")
    public GroupOrderResponse join(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                   @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearer,
                                   @Valid @RequestBody JoinGroupOrderRequest request) {
        return GroupOrderResponse.from(groups.join(actor, bearer, request.getInviteToken()), actor);
    }

    @GetMapping("/{groupId}")
    public GroupOrderResponse view(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                   @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearer,
                                   @PathVariable UUID groupId) {
        return GroupOrderResponse.from(groups.view(groupId, actor, bearer), actor);
    }

    @PutMapping("/{groupId}/items/{dishId}")
    public GroupOrderResponse setItem(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                      @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearer,
                                      @PathVariable UUID groupId, @PathVariable @NotBlank @Size(max = 32) String dishId,
                                      @Valid @RequestBody UpdateCartItemQuantityRequest request) {
        return GroupOrderResponse.from(groups.setItem(groupId, actor, bearer, dishId, request.getQuantity()), actor);
    }

    @DeleteMapping("/{groupId}/items/{dishId}")
    public GroupOrderResponse removeItem(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                         @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearer,
                                         @PathVariable UUID groupId, @PathVariable @NotBlank @Size(max = 32) String dishId) {
        return GroupOrderResponse.from(groups.removeItem(groupId, actor, bearer, dishId), actor);
    }

    @DeleteMapping("/{groupId}/invite")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeInvite(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                             @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearer,
                             @PathVariable UUID groupId) {
        groups.revokeInvite(groupId, actor, bearer);
    }

    @PostMapping("/{groupId}/preview")
    public GroupOrderResponse.Preview preview(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                              @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearer,
                                              @PathVariable UUID groupId) {
        return GroupOrderResponse.Preview.from(checkout.previewGroup(groupId, actor, bearer), actor);
    }
}
