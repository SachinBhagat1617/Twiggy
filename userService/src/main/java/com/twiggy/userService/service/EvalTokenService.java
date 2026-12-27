package com.twiggy.userService.service;

import com.twiggy.userService.dto.EvalTokenRequest;
import com.twiggy.userService.dto.TokenResponse;
import com.twiggy.userService.model.UserAccount;
import com.twiggy.userService.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class EvalTokenService {

    private final UserAccountRepository accountRepository;
    private final UserProfileService profileService;
    private final UserTokenIssuer tokenIssuer;

    @Transactional
    public TokenResponse createToken(EvalTokenRequest request) {
        UserAccount account = accountRepository.save(new UserAccount(UserAccount.AccountType.EVAL));
        profileService.createProfile(account, request, null);

        return new TokenResponse(tokenIssuer.issueMcpToken(account.getId()));
    }

}
