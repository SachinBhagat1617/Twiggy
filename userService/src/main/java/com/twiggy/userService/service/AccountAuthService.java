package com.twiggy.userService.service;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import com.twiggy.userService.dto.CredentialsRequest;
import com.twiggy.userService.dto.SignupRequest;
import com.twiggy.userService.dto.SignupResponse;
import com.twiggy.userService.dto.TokenResponse;
import com.twiggy.userService.model.UserAccount;
import com.twiggy.userService.model.UserCredentials;
import com.twiggy.userService.repository.UserAccountRepository;
import com.twiggy.userService.repository.UserCredentialsRepository;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountAuthService {

    private static final int MIN_PASSWORD_LENGTH = 8;
    private static final int MAX_PASSWORD_BYTES = 72;
    private static final String UNIQUE_EMAIL_CONSTRAINT = "uq_user_credentials_email_normalized";

    private final UserAccountRepository accountRepository;
    private final UserCredentialsRepository credentialsRepository;
    private final UserProfileService profileService;
    private final PasswordEncoder passwordEncoder;
    private final UserTokenIssuer tokenIssuer;
    private final String unknownUserPasswordHash;

    public AccountAuthService(
            UserAccountRepository accountRepository, UserCredentialsRepository credentialsRepository,
            UserProfileService profileService, PasswordEncoder passwordEncoder, UserTokenIssuer tokenIssuer) {
        this.accountRepository = accountRepository;
        this.credentialsRepository = credentialsRepository;
        this.profileService = profileService;
        this.passwordEncoder = passwordEncoder;
        this.tokenIssuer = tokenIssuer;
        // Run the same password check when an email has no credentials.
        this.unknownUserPasswordHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public SignupResponse signup(SignupRequest request) {
        String password = request.getPassword();
        if (password.codePointCount(0, password.length()) < MIN_PASSWORD_LENGTH || exceedsPasswordLimit(password)) {
            throw new IllegalArgumentException("Password must be at least 8 characters and at most 72 UTF-8 bytes");
        }

        String passwordHash = passwordEncoder.encode(password);
        UserAccount account = accountRepository.save(new UserAccount(UserAccount.AccountType.REGISTERED));
        profileService.createProfile(account, request.getProfile(), request.getProfile().getDisplayName());

        try {
            credentialsRepository.saveAndFlush(new UserCredentials(account, request.getEmail(), passwordHash));
        } catch (DataIntegrityViolationException exception) {
            if (exception.getCause() instanceof ConstraintViolationException violation
                    && UNIQUE_EMAIL_CONSTRAINT.equals(violation.getConstraintName())) {
                throw new EmailAlreadyRegisteredException(exception);
            }
            throw exception;
        }

        return new SignupResponse(account.getId());
    }

    public TokenResponse login(CredentialsRequest request) {
        String password = request.getPassword();
        if (exceedsPasswordLimit(password)) {
            throw new BadCredentialsException("Invalid email or password");
        }

        var credentials = credentialsRepository.findByEmailNormalized(request.getEmail());
        String storedHash = credentials.map(UserCredentials::getPasswordHash).orElse(unknownUserPasswordHash);
        if (!passwordEncoder.matches(password, storedHash) || credentials.isEmpty()) {
            throw new BadCredentialsException("Invalid email or password");
        }

        return new TokenResponse(tokenIssuer.issueLoginToken(credentials.orElseThrow().getUserId()));
    }

    @Transactional
    public void deleteAccount(UUID userId) {
        if (accountRepository.deleteAccountById(userId) == 0) {
            throw new BadCredentialsException("Account no longer exists");
        }
    }

    private static boolean exceedsPasswordLimit(String password) {
        return password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES;
    }
}
