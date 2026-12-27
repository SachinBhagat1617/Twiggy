package com.twiggy.orderingService.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.twiggy.orderingService.service.CartService.Constraints;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public class CartConstraintsRequest {
    @DecimalMin("0")
    @Digits(integer = 16, fraction = 2)
    private BigDecimal budgetCap;

    @PositiveOrZero
    private Integer maxEtaMinutes;

    @Size(max = 100)
    private List<@NotBlank @Size(max = 32) String> excludeAllergens;

    private boolean changeBudget;
    private boolean changeEta;

    @JsonSetter
    public void setBudgetCap(BigDecimal budgetCap) {
        this.budgetCap = budgetCap;
        changeBudget = true;
    }

    @JsonSetter
    public void setMaxEtaMinutes(Integer maxEtaMinutes) {
        this.maxEtaMinutes = maxEtaMinutes;
        changeEta = true;
    }

    @JsonSetter(nulls = Nulls.FAIL)
    public void setExcludeAllergens(List<String> excludeAllergens) {
        this.excludeAllergens = excludeAllergens;
    }

    @JsonAnySetter
    void rejectUnknownField(String name, Object value) {
        throw new IllegalArgumentException("Unknown cart constraint: " + name);
    }

    public Constraints toConstraints() {
        Long capPaise = budgetCap == null ? null : budgetCap.movePointRight(2).longValueExact();
        Set<String> excluded = excludeAllergens == null ? null : Set.copyOf(excludeAllergens);
        return new Constraints(changeBudget, capPaise, changeEta, maxEtaMinutes, excluded);
    }
}
