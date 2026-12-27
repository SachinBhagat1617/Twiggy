package com.twiggy.orderingService.repository;

import java.util.Optional;
import java.util.UUID;

import com.twiggy.orderingService.model.Confirmation;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface ConfirmationRepository extends JpaRepository<Confirmation, UUID> {
    Optional<Confirmation> findByIdAndUserId(UUID id, UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Confirmation> findForUpdateByIdAndUserId(UUID id, UUID userId);
}
