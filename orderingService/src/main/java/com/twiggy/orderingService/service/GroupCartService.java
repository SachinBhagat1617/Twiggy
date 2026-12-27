package com.twiggy.orderingService.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import com.twiggy.orderingService.model.GroupCart;
import com.twiggy.orderingService.model.GroupCartInvite;
import com.twiggy.orderingService.model.GroupCartItem;
import com.twiggy.orderingService.model.GroupMemberPolicy;
import com.twiggy.orderingService.model.PricedCart;
import com.twiggy.orderingService.model.Profile;
import com.twiggy.orderingService.repository.GroupCartInviteRepository;
import com.twiggy.orderingService.repository.GroupCartRepository;
import com.twiggy.orderingService.repository.OrderRepository;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class GroupCartService {
    private static final Duration INVITE_TTL = Duration.ofHours(24);
    private static final int MAX_MEMBERS = 100;
    private static final int MAX_DISHES = 100;
    private static final SecureRandom RANDOM = new SecureRandom();

    @Getter
    @AllArgsConstructor
    public static final class View {
        private final GroupCart group;
        private final PricedCart pricing;
    }

    @Getter
    @AllArgsConstructor
    public static final class Invite {
        private final View view;
        private final String token;
        private final Instant expiresAt;
    }

    @Getter
    @AllArgsConstructor
    static final class CheckoutQuote {
        private final GroupCart group;
        private final PricedCart pricing;
        private final String memberProfileVersions;
    }

    private final GroupCartRepository groups;
    private final GroupCartInviteRepository invites;
    private final OrderRepository orders;
    private final OrderingPolicyService policy;
    private final TransactionTemplate transactions;
    private final JsonMapper jsonMapper;

    public Invite create(UUID actor, String bearer, String restaurantId, Long budgetCap, Integer maxEtaMinutes) {
        Profile profile = policy.fetchProfile(actor, bearer);
        if (profile.getLat() == null || profile.getLng() == null) {
            throw new OrderingException(409, "DELIVERY_LOCATION_REQUIRED", "Set delivery coordinates to host a group order");
        }
        policy.requireGroupRestaurant(restaurantId, profile.getCity());
        long budget = budgetCap == null ? profile.getBudgetPaise() : Math.min(budgetCap, profile.getBudgetPaise());
        String token = newToken();
        return transactions.execute(status -> {
            Instant now = now();
            GroupCart group = groups.save(new GroupCart(actor, restaurantId, profile.getCity(), profile.getAddressText(),
                    profile.getLat(), profile.getLng(), budget, maxEtaMinutes, now));
            Instant expiresAt = now.plus(INVITE_TTL);
            invites.save(new GroupCartInvite(group.getId(), digest(token), expiresAt));
            return new Invite(new View(group.snapshot(), emptyPricing(group)), token, expiresAt);
        });
    }

    public View join(UUID actor, String bearer, String token) {
        policy.fetchProfile(actor, bearer);
        String digest = digest(token);
        GroupCart group = transactions.execute(status -> {
            UUID groupId = invites.findGroupCartIdByTokenDigest(digest).orElseThrow(GroupCartService::invalidInvite);
            GroupCart locked = lock(groupId);
            GroupCartInvite invite = invites.findByTokenDigest(digest).orElseThrow(GroupCartService::invalidInvite);
            Instant now = now();
            if (!locked.isOpen() || !invite.isActive(now)) {
                throw invalidInvite();
            }
            if (!locked.hasMember(actor) && locked.getMembers().size() >= MAX_MEMBERS) {
                throw new OrderingException(409, "GROUP_FULL", "The group has reached its member limit");
            }
            locked.addMember(actor, now);
            return locked.snapshot();
        });
        return viewWithPricing(group);
    }

    public View view(UUID groupId, UUID actor, String bearer) {
        policy.fetchProfile(actor, bearer);
        return viewWithPricing(memberSnapshot(groupId, actor));
    }

    public View setItem(UUID groupId, UUID actor, String bearer, String dishId, int quantity) {
        Profile actorProfile = policy.fetchProfile(actor, bearer);
        GroupCart snapshot = memberSnapshot(groupId, actor);
        requireOpen(snapshot);
        long revision = snapshot.getRevision();
        snapshot.setItem(actor, dishId, quantity, now());
        if (snapshot.getItems().stream().map(GroupCartItem::getDishId).distinct().count() > MAX_DISHES) {
            throw new OrderingException(400, "TOO_MANY_CART_ITEMS", "A group can contain up to 100 distinct dishes");
        }
        Map<UUID, GroupMemberPolicy> memberPolicies = memberPolicies(snapshot, actor, bearer);
        long budget = snapshot.getBudgetCapPaise();
        if (actor.equals(snapshot.getHostUserId())) {
            budget = Math.min(budget, actorProfile.getBudgetPaise());
        }
        PricedCart pricing = policy.evaluateGroup(snapshot, memberPolicies, budget, true);
        GroupCart saved = transactions.execute(status -> {
            GroupCart locked = lock(groupId);
            requireMember(locked, actor);
            requireRevision(locked, revision, "GROUP_CART_CHANGED");
            requireOpen(locked);
            locked.setItem(actor, dishId, quantity, now());
            return locked.snapshot();
        });
        return new View(saved, pricing);
    }

    public View removeItem(UUID groupId, UUID actor, String bearer, String dishId) {
        policy.fetchProfile(actor, bearer);
        GroupCart group = transactions.execute(status -> {
            GroupCart locked = lock(groupId);
            requireMember(locked, actor);
            requireOpen(locked);
            locked.removeItem(actor, dishId, now());
            return locked.snapshot();
        });
        return viewWithPricing(group);
    }

    public void revokeInvite(UUID groupId, UUID actor, String bearer) {
        policy.fetchProfile(actor, bearer);
        transactions.executeWithoutResult(status -> {
            GroupCart group = lock(groupId);
            requireHost(group, actor);
            invites.revokeAll(groupId, now());
        });
    }

    CheckoutQuote quoteForCheckout(UUID groupId, UUID actor, String bearer, Profile hostProfile) {
        GroupCart group = memberSnapshot(groupId, actor);
        requireHost(group, actor);
        requireOpen(group);
        if (group.getItems().isEmpty()) {
            throw new OrderingException(409, "CART_EMPTY", "Add a dish before previewing the group order");
        }
        Map<UUID, GroupMemberPolicy> memberPolicies = memberPolicies(group, actor, bearer);
        if (memberPolicies.get(actor).getProfileRevision() != hostProfile.getRevision()) {
            throw new OrderingException(409, "GROUP_PROFILE_CHANGED", "The host's profile changed. Preview the group order again");
        }
        long budget = Math.min(group.getBudgetCapPaise(), hostProfile.getBudgetPaise());
        PricedCart pricing = policy.evaluateGroup(group, memberPolicies, budget, true);
        Map<String, Long> revisions = new TreeMap<>();
        memberPolicies.forEach((id, member) -> revisions.put(id.toString(), member.getProfileRevision()));
        return new CheckoutQuote(group, pricing, jsonMapper.writeValueAsString(revisions));
    }

    GroupCart lock(UUID groupId) {
        return groups.findForUpdateById(groupId).orElseThrow(GroupCartService::groupNotFound);
    }

    void finalizeGroup(GroupCart locked, Instant now) {
        locked.markOrdered(now);
        invites.revokeAll(locked.getId(), now);
    }

    static void requireHost(GroupCart group, UUID actor) {
        requireMember(group, actor);
        if (!actor.equals(group.getHostUserId())) {
            throw new OrderingException(403, "GROUP_HOST_REQUIRED", "Only the host can perform this action");
        }
    }

    static void requireOpen(GroupCart group) {
        if (!group.isOpen()) {
            throw new OrderingException(409, "GROUP_ORDERED", "The group order has already been placed");
        }
    }

    static void requireRevision(GroupCart group, long revision, String code) {
        if (group.getRevision() != revision) {
            throw new OrderingException(409, code, "The shared cart changed. Refresh it and try again");
        }
    }

    GroupCart memberSnapshot(UUID groupId, UUID actor) {
        return transactions.execute(status -> {
            GroupCart group = lock(groupId);
            requireMember(group, actor);
            return group.snapshot();
        });
    }

    private Map<UUID, GroupMemberPolicy> memberPolicies(GroupCart group, UUID actor, String bearer) {
        requireMember(group, actor);
        Set<UUID> members = new HashSet<>();
        members.add(group.getHostUserId());
        for (GroupCartItem item : group.getItems()) {
            if (!group.hasMember(item.getMemberUserId())) {
                throw new IllegalStateException("Group item has no member");
            }
            members.add(item.getMemberUserId());
        }
        return policy.fetchGroupPolicies(group.getId(), members, bearer);
    }

    private View viewWithPricing(GroupCart group) {
        if (!group.isOpen()) {
            return new View(group, orders.findByGroupCartId(group.getId())
                    .map(order -> new PricedCart(order.getRestaurantId(), order.getRestaurantName(), order.getTotalPaise(),
                            order.getEtaMinutes(), order.getPrepMinutes(), order.getLat(), order.getLng(), order.getItems()))
                    .orElse(null));
        }
        try {
            return new View(group, policy.evaluateGroup(group, Map.of(), 0, false));
        } catch (OrderingException unavailablePricing) {
            return new View(group, null);
        }
    }

    private static PricedCart emptyPricing(GroupCart group) {
        return new PricedCart(group.getRestaurantId(), null, 0, null, 0, group.getLat(), group.getLng(), List.of());
    }

    static void requireMember(GroupCart group, UUID actor) {
        if (!group.hasMember(actor)) {
            throw groupNotFound();
        }
    }

    static OrderingException groupNotFound() {
        return new OrderingException(404, "GROUP_NOT_FOUND", "Group order was not found for this user");
    }

    private static OrderingException invalidInvite() {
        return new OrderingException(404, "GROUP_INVITE_INVALID", "This group invite is unavailable or expired");
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String digest(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
