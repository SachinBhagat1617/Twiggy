package com.twiggy.orderingService.controller;

import static com.twiggy.orderingService.config.OrderingGatewayFilter.ACTOR_ATTRIBUTE;
import static com.twiggy.orderingService.config.OrderingGatewayFilter.BEARER_TOKEN_ATTRIBUTE;

import java.util.List;
import java.util.UUID;

import com.twiggy.orderingService.dto.AddCartItemRequest;
import com.twiggy.orderingService.dto.AdvanceDemoDeliveryRequest;
import com.twiggy.orderingService.dto.CartConstraintsRequest;
import com.twiggy.orderingService.dto.CartResponse;
import com.twiggy.orderingService.dto.CartSelectionRequest;
import com.twiggy.orderingService.dto.OrderPreviewResponse;
import com.twiggy.orderingService.dto.OrderResponse;
import com.twiggy.orderingService.dto.PlaceOrderRequest;
import com.twiggy.orderingService.dto.PreviewCartRequest;
import com.twiggy.orderingService.dto.RecentOrderResponse;
import com.twiggy.orderingService.dto.ReconfirmationResponse;
import com.twiggy.orderingService.dto.SwapCartItemRequest;
import com.twiggy.orderingService.dto.UpdateCartItemQuantityRequest;
import com.twiggy.orderingService.model.Confirmation;
import com.twiggy.orderingService.service.CartService;
import com.twiggy.orderingService.service.CheckoutService;
import com.twiggy.orderingService.service.CheckoutService.Placement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class OrderingController {
    private final CartService carts;
    private final CheckoutService checkout;

    public OrderingController(CartService carts, CheckoutService checkout) {
        this.carts = carts;
        this.checkout = checkout;
    }

    @GetMapping("/cart")
    public CartResponse view(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                             @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken) {
        return CartResponse.from(carts.view(actor, bearerToken));
    }

    @DeleteMapping("/cart")
    public CartResponse clear(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                              @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken,
                              @RequestParam @Min(0) long expectedRevision) {
        return CartResponse.from(carts.clear(actor, bearerToken, expectedRevision));
    }

    @PatchMapping("/cart")
    public CartResponse constrain(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                  @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken,
                                  @Valid @RequestBody CartConstraintsRequest request) {
        return CartResponse.from(carts.constrain(actor, bearerToken, request.toConstraints()));
    }

    @PostMapping("/cart/items")
    public CartResponse add(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                            @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken,
                            @Valid @RequestBody AddCartItemRequest request) {
        CartConstraintsRequest requestedConstraints = request.getConstraints();
        var constraints = requestedConstraints == null ? null : requestedConstraints.toConstraints();
        return CartResponse.from(carts.add(actor, bearerToken, request.getDishId(), request.getQuantity(), constraints,
                request.isAllowOverBudget()));
    }

    @PostMapping(path = "/cart/items", params = "batch=true")
    public CartResponse addSelection(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                     @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken,
                                     @Valid @RequestBody CartSelectionRequest request) {
        return CartResponse.from(carts.addSelection(actor, bearerToken, request.toSelection()));
    }

    @PatchMapping("/cart/items/{dishId}")
    public CartResponse updateQuantity(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                       @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken,
                                       @PathVariable @Size(max = 32) String dishId,
                                       @Valid @RequestBody UpdateCartItemQuantityRequest request) {
        return CartResponse.from(carts.setQuantity(actor, bearerToken, dishId, request.getQuantity()));
    }

    @DeleteMapping("/cart/items/{dishId}")
    public CartResponse remove(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                               @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken,
                               @PathVariable @Size(max = 32) String dishId) {
        return CartResponse.from(carts.remove(actor, bearerToken, dishId));
    }

    @PostMapping("/cart/swap")
    public CartResponse swap(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                             @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken,
                             @Valid @RequestBody SwapCartItemRequest request) {
        return CartResponse.from(carts.swap(actor, bearerToken, request.getDishId(), request.getReplacementDishId()));
    }

    @PostMapping("/cart/preview")
    public OrderPreviewResponse preview(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                        @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken,
                                        @RequestBody(required = false) PreviewCartRequest request) {
        return OrderPreviewResponse.from(checkout.preview(actor, bearerToken, request != null && request.isAllowOverBudget()));
    }

    @PostMapping("/orders")
    public ResponseEntity<?> place(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                   @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken,
                                   @Valid @RequestBody PlaceOrderRequest request) {
        Placement result = checkout.place(actor, bearerToken, request.getConfirmationId());
        Confirmation second = result.getSecondApproval();
        if (second != null) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(ReconfirmationResponse.from(second, result.getPersonalBudgetPaise()));
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(OrderResponse.from(result.getOrder()));
    }

    @GetMapping("/orders")
    public List<OrderResponse> history(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                       @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken,
                                       @RequestParam(defaultValue = "0") @Min(0) int page,
                                       @RequestParam(defaultValue = "20") @Min(1) @Max(50) int limit) {
        return checkout.history(actor, bearerToken, page, limit).stream().map(OrderResponse::from).toList();
    }

    @GetMapping("/orders/recent")
    public List<RecentOrderResponse> recentDelivered(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                                    @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken) {
        return checkout.recentDelivered(actor, bearerToken).stream().map(RecentOrderResponse::from).toList();
    }

    @GetMapping("/orders/{orderId}")
    public OrderResponse track(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                               @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken,
                               @PathVariable UUID orderId) {
        return OrderResponse.from(checkout.track(actor, bearerToken, orderId));
    }

    @PostMapping("/orders/{orderId}/cancel")
    public OrderResponse cancel(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken,
                                @PathVariable UUID orderId) {
        return OrderResponse.from(checkout.cancel(actor, bearerToken, orderId));
    }

    @PostMapping("/orders/{orderId}/demo/advance")
    public OrderResponse advanceDemoDelivery(@RequestAttribute(ACTOR_ATTRIBUTE) UUID actor,
                                             @RequestAttribute(BEARER_TOKEN_ATTRIBUTE) String bearerToken,
                                             @PathVariable UUID orderId,
                                             @Valid @RequestBody AdvanceDemoDeliveryRequest request) {
        return OrderResponse.from(checkout.advanceDemoDelivery(actor, bearerToken, orderId, request.status()));
    }

}
