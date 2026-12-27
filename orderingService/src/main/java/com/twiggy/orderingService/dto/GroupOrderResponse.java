package com.twiggy.orderingService.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.twiggy.orderingService.model.GroupCart;
import com.twiggy.orderingService.model.GroupCartItem;
import com.twiggy.orderingService.model.OrderItem;
import com.twiggy.orderingService.model.PricedCart;
import com.twiggy.orderingService.service.CheckoutService.GroupPreview;
import com.twiggy.orderingService.service.GroupCartService.View;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public final class GroupOrderResponse {
    private final UUID groupId;
    private final UUID hostUserId;
    private final UUID currentUserId;
    private final String restaurantId;
    private final String restaurantName;
    private final long revision;
    private final String status;
    private final List<Item> items;
    private final BigDecimal total;
    private final Integer etaMinutes;
    private final BigDecimal budgetCap;
    private final Integer maxEtaMinutes;
    private final int memberCount;
    private final DeliveryLocation deliveryLocation;

    public static GroupOrderResponse from(View view, UUID actor) {
        GroupCart group = view.getGroup();
        PricedCart pricing = view.getPricing();
        Map<String, OrderItem> pricedItems = new HashMap<>();
        if (pricing != null) {
            for (OrderItem item : pricing.getItems()) {
                pricedItems.put(item.getDishId(), item);
            }
        }
        List<Item> items = group.getItems().stream()
                .sorted(Comparator.comparing(GroupCartItem::getMemberUserId).thenComparing(GroupCartItem::getDishId))
                .map(item -> Item.from(item, pricedItems.get(item.getDishId())))
                .toList();
        DeliveryLocation deliveryLocation = new DeliveryLocation("Host’s delivery location", group.getCity(),
                group.getHostUserId().equals(actor) ? group.getAddressText() : null);
        return new GroupOrderResponse(group.getId(), group.getHostUserId(), actor, group.getRestaurantId(),
                pricing == null ? null : pricing.getRestaurantName(), group.getRevision(), group.getStatus(), items,
                pricing == null ? null : BigDecimal.valueOf(pricing.getTotalPaise(), 2),
                pricing == null ? null : pricing.getEtaMinutes(),
                group.getBudgetCapPaise() == null ? null : BigDecimal.valueOf(group.getBudgetCapPaise(), 2),
                group.getMaxEtaMinutes(), group.getMembers().size(), deliveryLocation);
    }

    @Getter
    @AllArgsConstructor
    public static final class DeliveryLocation {
        private final String label;
        private final String city;
        private final String addressText;
    }

    @Getter
    @AllArgsConstructor
    public static final class Item {
        private final UUID memberUserId;
        private final String dishId;
        private final String name;
        private final int quantity;
        private final BigDecimal unitPrice;
        private final BigDecimal total;

        private static Item from(GroupCartItem item, OrderItem priced) {
            BigDecimal price = priced == null ? null : BigDecimal.valueOf(priced.getUnitPricePaise(), 2);
            return new Item(item.getMemberUserId(), item.getDishId(), priced == null ? null : priced.getName(),
                    item.getQuantity(), price, price == null ? null : price.multiply(BigDecimal.valueOf(item.getQuantity())));
        }
    }

    @Getter
    @AllArgsConstructor
    public static final class Invite {
        private final GroupOrderResponse group;
        private final String inviteToken;
        private final Instant inviteExpiresAt;
    }

    @Getter
    @AllArgsConstructor
    public static final class Preview {
        private final GroupOrderResponse group;
        private final UUID confirmationId;
        private final Instant expiresAt;
        private final boolean requiresReconfirmation;

        public static Preview from(GroupPreview preview, UUID actor) {
            return new Preview(GroupOrderResponse.from(preview.getView(), actor), preview.getConfirmationId(),
                    preview.getExpiresAt(), preview.isRequiresReconfirmation());
        }
    }
}
