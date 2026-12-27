package com.twiggy.userService.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class SignupRequest extends CredentialsRequest {

    @Valid
    @NotNull
    private SignupProfile profile;

    @Getter
    @Setter
    public static class SignupProfile extends ProfileRequest {
        private String displayName;
    }
}
