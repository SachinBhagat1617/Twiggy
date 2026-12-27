package com.twiggy.userService.model;

import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

@Entity
@Table(
        name = "user_credentials",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_user_credentials_email_normalized",
                columnNames = "email_normalized"))
public class UserCredentials {

    @Id
    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private UserAccount account;

    @Column(name = "email_normalized", length = 254, nullable = false)
    private String emailNormalized;

    @Column(name = "password_hash", length = 255, nullable = false)
    private String passwordHash;

    protected UserCredentials() {
    }

    public UserCredentials(UserAccount account, String emailNormalized, String passwordHash) {
        this.account = Objects.requireNonNull(account);
        this.emailNormalized = Objects.requireNonNull(emailNormalized);
        this.passwordHash = Objects.requireNonNull(passwordHash);
    }

    public UUID getUserId() {
        return userId;
    }

    public UserAccount getAccount() {
        return account;
    }

    public String getEmailNormalized() {
        return emailNormalized;
    }

    public String getPasswordHash() {
        return passwordHash;
    }
}
