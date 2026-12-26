package com.twiggy.userService.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.twiggy.userService.model.UserAccount;

public interface UserAccountRepository extends JpaRepository<UserAccount, UUID> {

    @Modifying
    @Query("delete from UserAccount account where account.id = :userId")
    int deleteAccountById(@Param("userId") UUID userId);
}
