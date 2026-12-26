package com.twiggy.orderingService.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.twiggy.orderingService.domain.OrderingData.Cart;
import com.twiggy.orderingService.domain.OrderingData.Confirmation;
import com.twiggy.orderingService.domain.OrderingData.Line;
import com.twiggy.orderingService.domain.OrderingData.Order;
import com.twiggy.orderingService.domain.OrderingData.QuotedLine;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OrderingStore {

    private final JdbcTemplate jdbc;
    private final JdbcClient query;

    public OrderingStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.query = JdbcClient.create(jdbc);
    }

    // All cart writers lock this row before reading or updating its dependent rows.
    public Cart lockCart(UUID userId) {
        jdbc.update("INSERT INTO carts (id, user_id) VALUES (?, ?) ON CONFLICT (user_id) DO NOTHING",
                UUID.randomUUID(), userId);
        CartRow row = query.sql("""
                SELECT id, user_id, restaurant_id, revision, budget_cap_paise, max_eta_minutes
                FROM carts WHERE user_id = ? FOR UPDATE
                """).param(userId).query(CartRow.class).single();
        Set<String> exclusions = query.sql("""
                SELECT allergen_code FROM cart_allergen_exclusions WHERE cart_id = ? ORDER BY allergen_code
                """).param(row.id()).query(String.class).set();
        Map<String, Integer> items = new LinkedHashMap<>();
        query.sql("SELECT dish_id, quantity FROM cart_items WHERE cart_id = ? ORDER BY dish_id")
                .param(row.id()).query(CartLine.class).list()
                .forEach(line -> items.put(line.dishId(), line.quantity()));
        return new Cart(row.id(), row.userId(), row.restaurantId(), row.revision(), row.budgetCapPaise(),
                row.maxEtaMinutes(), exclusions, items);
    }

    public void saveCart(Cart cart) {
        requireUpdate(jdbc.update("""
                UPDATE carts SET restaurant_id = ?, revision = ?, budget_cap_paise = ?, max_eta_minutes = ?,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = ? AND user_id = ?
                """, cart.restaurantId(), cart.revision(), cart.budgetCapPaise(), cart.maxEtaMinutes(),
                cart.id(), cart.userId()));
        jdbc.update("DELETE FROM cart_items WHERE cart_id = ?", cart.id());
        jdbc.batchUpdate("INSERT INTO cart_items (cart_id, dish_id, quantity) VALUES (?, ?, ?)",
                cart.items().entrySet().stream()
                        .map(item -> new Object[] {cart.id(), item.getKey(), item.getValue()}).toList());
        jdbc.update("DELETE FROM cart_allergen_exclusions WHERE cart_id = ?", cart.id());
        jdbc.batchUpdate("INSERT INTO cart_allergen_exclusions (cart_id, allergen_code) VALUES (?, ?)",
                cart.excludeAllergens().stream().map(code -> new Object[] {cart.id(), code}).toList());
    }

    public Confirmation findConfirmation(UUID confirmationId, UUID userId) {
        return readConfirmation(confirmationId, userId, false);
    }

    public Confirmation lockConfirmation(UUID confirmationId, UUID userId) {
        return readConfirmation(confirmationId, userId, true);
    }

    private Confirmation readConfirmation(UUID confirmationId, UUID userId, boolean lock) {
        String sql = """
                SELECT id, cart_id, user_id, cart_revision, profile_revision, quoted_total_paise, quoted_eta_minutes,
                    expires_at, stage, state
                FROM checkout_confirmations WHERE id = ? AND user_id = ?
                """;
        return query.sql(lock ? sql + "FOR UPDATE" : sql).params(confirmationId, userId)
                .query(ConfirmationRow.class).optional().map(row -> {
                    Map<String, QuotedLine> lines = new LinkedHashMap<>();
                    query.sql("""
                            SELECT dish_id, quantity, unit_price_paise FROM checkout_confirmation_items
                            WHERE confirmation_id = ? ORDER BY dish_id
                            """).param(row.id()).query(ConfirmationLine.class).list().forEach(line ->
                                    lines.put(line.dishId(), new QuotedLine(line.quantity(), line.unitPricePaise())));
                    return new Confirmation(row.id(), row.cartId(), row.userId(), row.cartRevision(),
                            row.profileRevision(), row.quotedTotalPaise(), row.quotedEtaMinutes(), row.expiresAt().toInstant(),
                            "SECOND_APPROVAL".equals(row.stage()), row.state(), lines);
                }).orElse(null);
    }

    public void saveConfirmation(Confirmation confirmation, UUID priorId, Instant now) {
        jdbc.update("""
                INSERT INTO checkout_confirmations (id, cart_id, user_id, cart_revision, profile_revision,
                    quoted_total_paise, quoted_eta_minutes, created_at, expires_at, stage, state, prior_confirmation_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, confirmation.id(), confirmation.cartId(), confirmation.userId(), confirmation.cartRevision(),
                confirmation.profileRevision(), confirmation.totalPaise(), confirmation.etaMinutes(), utc(now),
                utc(confirmation.expiresAt()), confirmation.secondApproval() ? "SECOND_APPROVAL" : "INITIAL",
                confirmation.state(), priorId);
        jdbc.batchUpdate("""
                INSERT INTO checkout_confirmation_items (confirmation_id, dish_id, quantity, unit_price_paise)
                VALUES (?, ?, ?, ?)
                """, confirmation.lines().entrySet().stream().map(line -> new Object[] {
                        confirmation.id(), line.getKey(), line.getValue().quantity(), line.getValue().unitPricePaise()
                }).toList());
    }

    public void changeConfirmationState(UUID id, String state, Instant now) {
        requireUpdate(jdbc.update("""
                UPDATE checkout_confirmations SET state = ?, consumed_at = ? WHERE id = ? AND state = 'ACTIVE'
                """, state, "CONSUMED".equals(state) ? utc(now) : null, id));
    }

    public void insertOrder(Order order) {
        jdbc.update("""
                INSERT INTO orders (id, user_id, cart_id, cart_revision, confirmation_id, restaurant_id, restaurant_name,
                    delivery_city, delivery_address_text, delivery_lat, delivery_lng, total_paise, eta_minutes, placed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, order.id(), order.userId(), order.cartId(), order.cartRevision(), order.confirmationId(),
                order.restaurantId(), order.restaurantName(), order.city(), order.addressText(), order.lat(), order.lng(),
                order.totalPaise(), order.etaMinutes(), utc(order.placedAt()));
        jdbc.batchUpdate("""
                INSERT INTO order_items (order_id, dish_id, dish_name, quantity, unit_price_paise) VALUES (?, ?, ?, ?, ?)
                """, order.items().stream().map(line -> new Object[] {
                        order.id(), line.dishId(), line.name(), line.quantity(), line.unitPricePaise()
                }).toList());
    }

    public Order findOrder(UUID orderId, UUID userId) {
        return readOrder(orderId, userId, false);
    }

    public Order lockOrder(UUID orderId, UUID userId) {
        return readOrder(orderId, userId, true);
    }

    private Order readOrder(UUID orderId, UUID userId, boolean lock) {
        String sql = """
                SELECT id, user_id, cart_id, cart_revision, confirmation_id, restaurant_id, restaurant_name,
                    delivery_city, delivery_address_text, delivery_lat, delivery_lng, total_paise, eta_minutes,
                    placed_at, cancelled_at
                FROM orders WHERE id = ? AND user_id = ?
                """;
        return query.sql(lock ? sql + "FOR UPDATE" : sql).params(orderId, userId).query(OrderRow.class)
                .optional().map(row -> {
                    List<Line> lines = query.sql("""
                            SELECT dish_id, dish_name AS name, quantity, unit_price_paise FROM order_items
                            WHERE order_id = ? ORDER BY dish_id
                            """).param(row.id()).query(Line.class).list();
                    return new Order(row.id(), row.userId(), row.cartId(), row.cartRevision(), row.confirmationId(),
                            row.restaurantId(), row.restaurantName(), row.deliveryCity(), row.deliveryAddressText(),
                            row.deliveryLat(), row.deliveryLng(), row.totalPaise(), row.etaMinutes(), row.placedAt().toInstant(),
                            row.cancelledAt() == null ? null : row.cancelledAt().toInstant(), lines);
                }).orElse(null);
    }

    public void cancelOrder(UUID orderId, Instant now) {
        requireUpdate(jdbc.update("UPDATE orders SET cancelled_at = ? WHERE id = ? AND cancelled_at IS NULL",
                utc(now), orderId));
    }

    private static OffsetDateTime utc(Instant timestamp) {
        return timestamp.atOffset(ZoneOffset.UTC);
    }

    private static void requireUpdate(int updatedRows) {
        if (updatedRows != 1) {
            throw new IllegalStateException("Expected to update one locked Ordering row");
        }
    }

    private record CartRow(UUID id, UUID userId, String restaurantId, long revision, Long budgetCapPaise,
                           Integer maxEtaMinutes) {}

    private record CartLine(String dishId, int quantity) {}

    private record ConfirmationRow(UUID id, UUID cartId, UUID userId, long cartRevision, long profileRevision,
                                   long quotedTotalPaise, int quotedEtaMinutes, OffsetDateTime expiresAt,
                                   String stage, String state) {}

    private record ConfirmationLine(String dishId, int quantity, long unitPricePaise) {}

    private record OrderRow(UUID id, UUID userId, UUID cartId, long cartRevision, UUID confirmationId,
                            String restaurantId, String restaurantName, String deliveryCity, String deliveryAddressText,
                            BigDecimal deliveryLat, BigDecimal deliveryLng, long totalPaise, int etaMinutes,
                            OffsetDateTime placedAt, OffsetDateTime cancelledAt) {}
}
