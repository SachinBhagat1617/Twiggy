package com.twiggy.userService.repository;

import java.util.Optional;
import java.util.UUID;

import com.twiggy.userService.model.UserMcpToken;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserMcpTokenRepository extends JpaRepository<UserMcpToken, UUID> {

    Optional<UserMcpToken> findByTokenHash(String tokenHash);
}
