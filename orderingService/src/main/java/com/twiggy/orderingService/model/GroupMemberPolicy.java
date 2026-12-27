package com.twiggy.orderingService.model;

import java.util.Set;
import java.util.UUID;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class GroupMemberPolicy {
    private UUID userId;
    private String displayName;
    private String diet;
    private Set<String> allergens;
    private Long profileRevision;
    private Long budgetPaise;
}
