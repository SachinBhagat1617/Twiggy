package com.twiggy.userService.dto;

import java.math.BigDecimal;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

@Getter
public class ProfilePatchRequest {

    @Setter
    @JsonSetter(nulls = Nulls.FAIL)
    private String diet;

    @Setter
    @JsonSetter(nulls = Nulls.FAIL)
    private List<String> allergens;

    @Setter
    @JsonSetter(nulls = Nulls.FAIL)
    private String city;

    @Setter
    @JsonSetter(nulls = Nulls.FAIL)
    private BigDecimal budget;

    @Setter
    @JsonSetter(nulls = Nulls.FAIL)
    private Long expectedProfileRevision;

    private String displayName;
    private String addressText;
    private BigDecimal lat;
    private BigDecimal lng;

    @Getter(AccessLevel.NONE)
    private boolean displayNamePresent;

    @Getter(AccessLevel.NONE)
    private boolean addressPresent;

    @Getter(AccessLevel.NONE)
    private boolean latPresent;

    @Getter(AccessLevel.NONE)
    private boolean lngPresent;

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
        this.displayNamePresent = true;
    }

    public void setAddressText(String addressText) {
        this.addressText = addressText;
        this.addressPresent = true;
    }

    public void setLat(BigDecimal lat) {
        this.lat = lat;
        this.latPresent = true;
    }

    public void setLng(BigDecimal lng) {
        this.lng = lng;
        this.lngPresent = true;
    }

    public boolean hasDisplayName() {
        return displayNamePresent;
    }

    public boolean hasAddressText() {
        return addressPresent;
    }

    public boolean hasLat() {
        return latPresent;
    }

    public boolean hasLng() {
        return lngPresent;
    }

    @JsonAnySetter
    void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("Unknown profile field: " + field);
    }
}
