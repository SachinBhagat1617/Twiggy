package com.twiggy.userService.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties({"addressText", "lat", "lng"})
public class EvalTokenRequest extends ProfileRequest {
}
