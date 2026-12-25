package com.twiggy.userService.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.twiggy.userService.model.UserProfile;

public interface UserProfileRepository extends JpaRepository<UserProfile, UUID> {
}
