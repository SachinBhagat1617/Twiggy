package com.twiggy.orderingService.controller;

import java.util.UUID;

import com.twiggy.orderingService.controller.OrderingRequests.AddDish;
import com.twiggy.orderingService.controller.OrderingRequests.ConstraintsPatch;
import com.twiggy.orderingService.controller.OrderingRequests.PlaceOrder;
import com.twiggy.orderingService.controller.OrderingRequests.SetQuantity;
import com.twiggy.orderingService.controller.OrderingRequests.SwapDish;
import com.twiggy.orderingService.controller.OrderingResponses.CartResponse;
import com.twiggy.orderingService.controller.OrderingResponses.ErrorResponse;
import com.twiggy.orderingService.controller.OrderingResponses.OrderResponse;
import com.twiggy.orderingService.controller.OrderingResponses.PreviewResponse;
import com.twiggy.orderingService.controller.OrderingResponses.ReconfirmationResponse;
import com.twiggy.orderingService.domain.OrderingData.Confirmation;
import com.twiggy.orderingService.domain.OrderingException;
import com.twiggy.orderingService.service.CartService;
import com.twiggy.orderingService.service.CheckoutService;
import com.twiggy.orderingService.service.CheckoutService.Placement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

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
    public CartResponse view(@AuthenticationPrincipal Jwt jwt) {
        return CartResponse.from(carts.view(actor(jwt), jwt.getTokenValue()));
    }

    @PatchMapping("/cart")
    public CartResponse constrain(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ConstraintsPatch request) {
        return CartResponse.from(carts.constrain(actor(jwt), jwt.getTokenValue(), request.toConstraints()));
    }

    @PostMapping("/cart/items")
    public CartResponse add(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody AddDish request) {
        var constraints = request.constraints() == null ? null : request.constraints().toConstraints();
        return CartResponse.from(carts.add(actor(jwt), jwt.getTokenValue(), request.dishId(), request.quantity(), constraints));
    }

    @PatchMapping("/cart/items/{dishId}")
    public CartResponse updateQuantity(@AuthenticationPrincipal Jwt jwt, @PathVariable @Size(max = 32) String dishId,
                                       @Valid @RequestBody SetQuantity request) {
        return CartResponse.from(carts.setQuantity(actor(jwt), jwt.getTokenValue(), dishId, request.quantity()));
    }

    @DeleteMapping("/cart/items/{dishId}")
    public CartResponse remove(@AuthenticationPrincipal Jwt jwt, @PathVariable @Size(max = 32) String dishId) {
        return CartResponse.from(carts.remove(actor(jwt), jwt.getTokenValue(), dishId));
    }

    @PostMapping("/cart/swap")
    public CartResponse swap(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody SwapDish request) {
        return CartResponse.from(carts.swap(actor(jwt), jwt.getTokenValue(), request.dishId(), request.replacementDishId()));
    }

    @PostMapping("/cart/preview")
    public PreviewResponse preview(@AuthenticationPrincipal Jwt jwt) {
        return PreviewResponse.from(checkout.preview(actor(jwt), jwt.getTokenValue()));
    }

    @PostMapping("/orders")
    public ResponseEntity<?> place(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody PlaceOrder request) {
        Placement result = checkout.place(actor(jwt), jwt.getTokenValue(), request.confirmationId());
        Confirmation second = result.secondApproval();
        if (second != null) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(new ReconfirmationResponse("RECONFIRM_REQUIRED",
                    "Orders above ₹2,000 require a second approval", second.id(), second.expiresAt()));
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(OrderResponse.from(result.order()));
    }

    @GetMapping("/orders/{orderId}")
    public OrderResponse track(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID orderId) {
        return OrderResponse.from(checkout.track(actor(jwt), jwt.getTokenValue(), orderId));
    }

    @PostMapping("/orders/{orderId}/cancel")
    public OrderResponse cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID orderId) {
        return OrderResponse.from(checkout.cancel(actor(jwt), jwt.getTokenValue(), orderId));
    }

    @ExceptionHandler(OrderingException.class)
    ResponseEntity<ErrorResponse> orderingError(OrderingException error) {
        return ResponseEntity.status(error.httpStatus()).body(new ErrorResponse(error.code(), error.getMessage()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class, HandlerMethodValidationException.class})
    ResponseEntity<ErrorResponse> invalidRequest() {
        return ResponseEntity.badRequest().body(new ErrorResponse("INVALID_REQUEST", "Provide valid ordering fields"));
    }

    private static UUID actor(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }
}
