package com.twiggy.orderingService.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.twiggy.orderingService.model.Order;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderRepository extends JpaRepository<Order, UUID> {
    @EntityGraph(attributePaths = "items")
    Optional<Order> findByIdAndUserId(UUID id, UUID userId);

    @EntityGraph(attributePaths = "items")
    Optional<Order> findByGroupCartId(UUID groupCartId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Order> findForUpdateByIdAndUserId(UUID id, UUID userId);

    @Query("select o.id from CustomerOrder o where o.userId = :userId order by o.placedAt desc, o.id desc")
    List<UUID> findHistoryIds(@Param("userId") UUID userId, Pageable page);

    @EntityGraph(attributePaths = "items")
    List<Order> findDistinctByUserIdAndIdInOrderByPlacedAtDescIdDesc(UUID userId, List<UUID> ids);

    @Query(value = """
            SELECT * FROM orders
            WHERE user_id = :userId AND group_cart_id IS NULL AND cancelled_at IS NULL
                AND (demo_delivered_at <= :now OR placed_at + make_interval(mins => eta_minutes) <= :now)
            ORDER BY placed_at DESC, id DESC
            LIMIT 5
            """, nativeQuery = true)
    List<Order> findRecentDeliveredPersonalOrders(@Param("userId") UUID userId, @Param("now") Instant now);
}
