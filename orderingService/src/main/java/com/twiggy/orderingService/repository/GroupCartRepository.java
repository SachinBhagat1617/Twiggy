package com.twiggy.orderingService.repository;

import java.util.Optional;
import java.util.UUID;

import com.twiggy.orderingService.model.GroupCart;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupCartRepository extends JpaRepository<GroupCart, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select cart from GroupCart cart where cart.id = :id")
    Optional<GroupCart> findForUpdateById(@Param("id") UUID id);

    @Query("select count(cart) > 0 from GroupCart cart join cart.members joinedAt where cart.id = :id and key(joinedAt) = :actor")
    boolean hasMember(@Param("id") UUID id, @Param("actor") UUID actor);
}
