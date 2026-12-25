package com.twiggy.userService.service;

public class EmailAlreadyRegisteredException extends RuntimeException {

    public EmailAlreadyRegisteredException(Throwable cause) {
        super("This email is already registered", cause);
    }
}
