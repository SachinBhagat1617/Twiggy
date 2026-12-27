package com.twiggy.orderingService.service;

import static com.twiggy.orderingService.model.GroupChatMessage.Kind.MEMBER;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.twiggy.orderingService.dto.GroupChatContext;
import com.twiggy.orderingService.dto.GroupChatMessageResponse;
import com.twiggy.orderingService.model.GroupCart;
import com.twiggy.orderingService.model.GroupChatMessage;
import com.twiggy.orderingService.model.GroupMemberPolicy;
import com.twiggy.orderingService.repository.GroupCartRepository;
import com.twiggy.orderingService.repository.GroupChatMessageRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
public class GroupChatService {
    private final GroupCartService groups;
    private final GroupCartRepository groupRepository;
    private final GroupChatMessageRepository messages;
    private final OrderingPolicyService policy;
    private final TransactionTemplate transactions;

    public List<GroupChatMessageResponse> history(UUID groupId, UUID actor, String bearer, Long after) {
        if (!groupRepository.hasMember(groupId, actor)) {
            throw GroupCartService.groupNotFound();
        }
        policy.fetchProfile(actor, bearer);
        List<GroupChatMessage> result = after == null
                ? messages.findTop50ByGroupCartIdOrderByIdDesc(groupId).reversed()
                : messages.findTop50ByGroupCartIdAndIdGreaterThanOrderByIdAsc(groupId, after);
        return result.stream().map(GroupChatMessageResponse::from).toList();
    }

    public GroupChatMessageResponse post(UUID groupId, UUID actor, String bearer, String text) {
        GroupCart snapshot = groups.memberSnapshot(groupId, actor);
        GroupCartService.requireOpen(snapshot);
        GroupMemberPolicy sender = policy.fetchGroupPolicies(groupId, Set.of(actor), bearer).get(actor);
        String senderName = displayName(snapshot, sender);

        return transactions.execute(status -> {
            GroupCart group = groups.lock(groupId);
            GroupCartService.requireMember(group, actor);
            GroupCartService.requireOpen(group);
            return GroupChatMessageResponse.from(messages.save(GroupChatMessage.member(groupId, actor, senderName,
                    text.strip(), now())));
        });
    }

    public GroupChatMessageResponse reply(UUID groupId, UUID actor, String bearer, long sourceId,
                                          String text, UUID recipientId, String suggestedDishId,
                                          List<String> suggestedDishIds) {
        if (suggestedDishIds != null && (suggestedDishId != null
                || Set.copyOf(suggestedDishIds).size() != suggestedDishIds.size())) {
            throw new OrderingException(400, "INVALID_GROUP_DISH_CHOICES", "Provide distinct dish choices in one field");
        }
        policy.fetchProfile(actor, bearer);
        return transactions.execute(status -> {
            GroupCart group = groups.lock(groupId);
            GroupCartService.requireMember(group, actor);
            messages.findByGroupCartIdAndId(groupId, sourceId)
                    .filter(message -> message.getKind() == MEMBER && actor.equals(message.getSenderId()))
                    .orElseThrow(() -> new OrderingException(404, "GROUP_MESSAGE_NOT_FOUND", "Group message was not found"));

            var existing = messages.findByGroupCartIdAndReplyToId(groupId, sourceId);
            if (existing.isPresent()) {
                return GroupChatMessageResponse.from(existing.get());
            }
            GroupCartService.requireOpen(group);
            if (recipientId != null) {
                GroupCartService.requireMember(group, recipientId);
            } else if (suggestedDishId != null || suggestedDishIds != null) {
                throw new OrderingException(400, "GROUP_REPLY_RECIPIENT_REQUIRED", "Choose a member for a dish suggestion");
            }
            return GroupChatMessageResponse.from(messages.save(GroupChatMessage.genie(groupId, sourceId, text.strip(),
                    recipientId, suggestedDishId, suggestedDishIds, now())));
        });
    }

    public GroupChatContext context(UUID groupId, UUID actor, String bearer) {
        GroupCartService.View view = groups.view(groupId, actor, bearer);
        GroupCart group = view.getGroup();
        var joined = group.getMembers();
        Map<UUID, GroupMemberPolicy> policies = policy.fetchGroupPolicies(groupId, joined.keySet(), bearer);
        List<GroupChatContext.Member> members = joined.entrySet().stream()
                .sorted(Map.Entry.<UUID, Instant>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                .map(entry -> policies.get(entry.getKey()))
                .map(member -> new GroupChatContext.Member(member.getUserId(), displayName(group, member),
                        member.getDiet(), member.getAllergens()))
                .toList();
        Long storedCap = group.getBudgetCapPaise();
        Long hostBudget = policies.get(group.getHostUserId()).getBudgetPaise();
        Long cap = storedCap;
        if (hostBudget != null && (cap == null || hostBudget < cap)) {
            cap = hostBudget;
        }
        BigDecimal total = view.getPricing() == null ? null : BigDecimal.valueOf(view.getPricing().getTotalPaise(), 2);
        if (group.getItems().isEmpty()) {
            total = BigDecimal.ZERO;
        }
        return new GroupChatContext(group.getHostUserId(), group.getRestaurantId(),
                group.getCity(), group.getLat(), group.getLng(), cap == null ? null : BigDecimal.valueOf(cap, 2),
                group.getMaxEtaMinutes(), total, group.getStatus(), members);
    }

    private static String displayName(GroupCart group, GroupMemberPolicy member) {
        if (member.getDisplayName() != null && !member.getDisplayName().isBlank()) {
            return member.getDisplayName();
        }
        if (group.getHostUserId().equals(member.getUserId())) {
            return "Host";
        }
        return "Guest " + member.getUserId().toString().substring(0, 8);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
