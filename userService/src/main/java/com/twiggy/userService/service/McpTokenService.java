package com.twiggy.userService.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Principal;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import com.twiggy.userService.model.UserAccount;
import com.twiggy.userService.model.UserMcpToken;
import com.twiggy.userService.repository.UserAccountRepository;
import com.twiggy.userService.repository.UserMcpTokenRepository;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class McpTokenService {

    public static final String TOKEN_PREFIX = "twg_mcp_";

    private static final Set<Integer> DURATIONS_IN_DAYS = Set.of(1, 7, 30, 90);
    private static final int MAX_DURATION_DAYS = 90;
    private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern TOKEN_FORMAT = Pattern.compile(TOKEN_PREFIX + "[A-Za-z0-9_-]{43}");

    private final UserAccountRepository accounts;
    private final UserMcpTokenRepository tokens;

    @Transactional(readOnly = true)
    public Instant findActiveExpiry(UUID userId) {
        requireRegisteredAccount(accounts.findById(userId)
                .orElseThrow(() -> new BadCredentialsException("Account no longer exists")));
        return tokens.findById(userId)
                .map(UserMcpToken::getExpiresAt)
                .filter(expiresAt -> expiresAt.isAfter(Instant.now()))
                .orElse(null);
    }

    @Transactional
    public IssuedToken issue(UUID userId, Integer durationDays, Instant customExpiry) {
        lockRegisteredAccount(userId);
        Instant expiresAt = resolveExpiry(durationDays, customExpiry, Instant.now());

        byte[] randomBytes = new byte[32];
        RANDOM.nextBytes(randomBytes);
        String token = TOKEN_PREFIX + BASE64_URL.encodeToString(randomBytes);
        UserMcpToken credential = tokens.findById(userId).orElseGet(() -> new UserMcpToken(userId));
        credential.replace(hash(token), expiresAt);
        tokens.save(credential);
        return new IssuedToken(token, expiresAt);
    }

    @Transactional
    public void revoke(UUID userId) {
        lockRegisteredAccount(userId);
        tokens.deleteById(userId);
    }

    @Transactional(readOnly = true)
    public TokenIdentity authenticate(String bearer) {
        if (!TOKEN_FORMAT.matcher(bearer).matches()) {
            throw invalidToken();
        }
        UserMcpToken credential = tokens.findByTokenHash(hash(bearer))
                .filter(token -> token.getExpiresAt().isAfter(Instant.now()))
                .orElseThrow(McpTokenService::invalidToken);
        return new TokenIdentity(credential.getUserId(), credential.getExpiresAt());
    }

    private void lockRegisteredAccount(UUID userId) {
        // Lock the account row even when no token exists yet so rotation and revocation serialize.
        requireRegisteredAccount(accounts.findForUpdateById(userId)
                .orElseThrow(() -> new BadCredentialsException("Account no longer exists")));
    }

    private static void requireRegisteredAccount(UserAccount account) {
        if (account.getAccountType() != UserAccount.AccountType.REGISTERED) {
            throw new AccessDeniedException("A registered account is required");
        }
    }

    private static Instant resolveExpiry(Integer durationDays, Instant customExpiry, Instant now) {
        if ((durationDays == null) == (customExpiry == null)) {
            throw new IllegalArgumentException("Provide either durationDays or expiresAt");
        }
        if (durationDays != null && !DURATIONS_IN_DAYS.contains(durationDays)) {
            throw new IllegalArgumentException("durationDays must be 1, 7, 30, or 90");
        }
        Instant expiresAt = customExpiry != null ? customExpiry : now.plus(durationDays, ChronoUnit.DAYS);
        expiresAt = expiresAt.truncatedTo(ChronoUnit.MICROS);
        if (!expiresAt.isAfter(now) || expiresAt.isAfter(now.plus(MAX_DURATION_DAYS, ChronoUnit.DAYS))) {
            throw new IllegalArgumentException("Expiry must be in the future and within 90 days");
        }
        return expiresAt;
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static BadCredentialsException invalidToken() {
        return new BadCredentialsException("Invalid or expired MCP token");
    }

    @Getter
    @RequiredArgsConstructor
    public static class TokenIdentity implements Principal {
        private final UUID userId;
        private final Instant expiresAt;

        @Override
        public String getName() {
            return userId.toString();
        }
    }

    @Getter
    @RequiredArgsConstructor
    public static class IssuedToken {
        private final String token;
        private final Instant expiresAt;
    }
}
