package com.twiggy.orderingService.repository;

import java.util.Optional;
import java.util.UUID;

import com.twiggy.orderingService.model.Cart;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CartRepository extends JpaRepository<Cart, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Cart> findForUpdateByUserId(UUID userId);

    // The unique owner constraint keeps concurrent first requests on the same cart.
    @Modifying
    @Query(value = """
            INSERT INTO carts (id, user_id) VALUES (:id, :userId)
            ON CONFLICT (user_id) DO NOTHING
            """, nativeQuery = true)
    void insertIfMissing(@Param("id") UUID id, @Param("userId") UUID userId);
}
