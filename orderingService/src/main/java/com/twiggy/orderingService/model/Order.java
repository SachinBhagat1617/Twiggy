package com.twiggy.orderingService.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity(name = "CustomerOrder")
@Table(name = "orders")
@Getter
public class Order {
    public enum DemoDeliveryStage { ACCEPTED, PREPARING, OUT_FOR_DELIVERY, DELIVERED }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "cart_id", updatable = false)
    private UUID cartId;

    @Column(name = "group_cart_id", unique = true, updatable = false)
    private UUID groupCartId;

    @Column(name = "cart_revision", nullable = false, updatable = false)
    private long cartRevision;

    @Column(name = "confirmation_id", nullable = false, unique = true, updatable = false)
    private UUID confirmationId;

    @Column(name = "restaurant_id", length = 32, nullable = false, updatable = false)
    private String restaurantId;

    @Column(name = "restaurant_name", length = 120, nullable = false, updatable = false)
    private String restaurantName;

    @Column(name = "delivery_city", length = 120, nullable = false, updatable = false)
    private String city;

    @Column(name = "delivery_address_text", length = 500, updatable = false)
    private String addressText;

    @Column(name = "delivery_lat", precision = 9, scale = 6, nullable = false, updatable = false)
    private BigDecimal lat;

    @Column(name = "delivery_lng", precision = 9, scale = 6, nullable = false, updatable = false)
    private BigDecimal lng;

    @Column(name = "total_paise", nullable = false, updatable = false)
    private long totalPaise;

    @Column(name = "eta_minutes", nullable = false, updatable = false)
    private int etaMinutes;

    @Column(name = "prep_minutes", updatable = false)
    private Integer prepMinutes;

    @Column(name = "placed_at", nullable = false, updatable = false)
    private Instant placedAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "demo_delivery_stage", length = 16)
    private DemoDeliveryStage demoDeliveryStage;

    @Column(name = "demo_delivered_at")
    private Instant demoDeliveredAt;

    @ElementCollection
    @CollectionTable(name = "order_items", joinColumns = @JoinColumn(name = "order_id"))
    @OrderBy("dishId ASC")
    private List<OrderItem> items = new ArrayList<>();

    protected Order() {
    }

    public Order(UUID userId, UUID cartId, long cartRevision, UUID confirmationId,
                 String restaurantId, String restaurantName, String city, String addressText,
                 BigDecimal lat, BigDecimal lng, long totalPaise, int etaMinutes, Integer prepMinutes,
                 Instant placedAt, List<OrderItem> items) {
        this(userId, cartId, null, cartRevision, confirmationId, restaurantId, restaurantName, city, addressText,
                lat, lng, totalPaise, etaMinutes, prepMinutes, placedAt, items);
    }

    public Order(UUID userId, UUID cartId, UUID groupCartId, long cartRevision, UUID confirmationId,
                 String restaurantId, String restaurantName, String city, String addressText,
                 BigDecimal lat, BigDecimal lng, long totalPaise, int etaMinutes, Integer prepMinutes,
                 Instant placedAt, List<OrderItem> items) {
        this.userId = userId;
        this.cartId = cartId;
        this.groupCartId = groupCartId;
        this.cartRevision = cartRevision;
        this.confirmationId = confirmationId;
        this.restaurantId = restaurantId;
        this.restaurantName = restaurantName;
        this.city = city;
        this.addressText = addressText;
        this.lat = lat;
        this.lng = lng;
        this.totalPaise = totalPaise;
        this.etaMinutes = etaMinutes;
        this.prepMinutes = prepMinutes;
        this.placedAt = placedAt;
        this.items.addAll(List.copyOf(items));
    }

    public List<OrderItem> getItems() {
        return List.copyOf(items);
    }

    public void cancel(Instant now) {
        if (cancelledAt != null) {
            throw new IllegalStateException("Expected an order that has not been cancelled");
        }
        cancelledAt = now;
    }

    public void advanceDemoDelivery(DemoDeliveryStage next, Instant now) {
        Objects.requireNonNull(next);
        Objects.requireNonNull(now);
        if (cancelledAt != null || (demoDeliveryStage != null && next.compareTo(demoDeliveryStage) <= 0)) {
            throw new IllegalStateException("Demo delivery progress must move forward on a non-cancelled order");
        }
        demoDeliveryStage = next;
        if (next == DemoDeliveryStage.DELIVERED) {
            demoDeliveredAt = now;
        }
    }

    public Order snapshot() {
        Order copy = new Order(userId, cartId, groupCartId, cartRevision, confirmationId, restaurantId, restaurantName, city,
                addressText, lat, lng, totalPaise, etaMinutes, prepMinutes, placedAt, items);
        copy.id = id;
        copy.cancelledAt = cancelledAt;
        copy.demoDeliveryStage = demoDeliveryStage;
        copy.demoDeliveredAt = demoDeliveredAt;
        return copy;
    }
}
