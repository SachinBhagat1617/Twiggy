package com.twiggy.orderingService.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.twiggy.orderingService.dto.GroupChatContext;
import com.twiggy.orderingService.dto.GroupChatMessageResponse;
import com.twiggy.orderingService.model.GroupCart;
import com.twiggy.orderingService.model.GroupChatMessage;
import com.twiggy.orderingService.model.GroupMemberPolicy;
import com.twiggy.orderingService.repository.GroupCartRepository;
import com.twiggy.orderingService.repository.GroupChatMessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class GroupChatServiceTests {
    private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");
    private static final String TOKEN = "user-token";

    private final UUID groupId = UUID.randomUUID();
    private final UUID host = UUID.randomUUID();
    private final UUID guest = UUID.randomUUID();
    private final GroupCartService groups = mock(GroupCartService.class);
    private final GroupCartRepository groupRepository = mock(GroupCartRepository.class);
    private final GroupChatMessageRepository messages = mock(GroupChatMessageRepository.class);
    private final OrderingPolicyService policy = mock(OrderingPolicyService.class);
    private GroupChatService chat;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        chat = new GroupChatService(groups, groupRepository, messages, policy, new TransactionTemplate(manager));
    }

    @Test
    void doesNotReadMessagesOutsideTheCallersGroup() {
        assertThatThrownBy(() -> chat.history(groupId, guest, TOKEN, 1L))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("GROUP_NOT_FOUND"));
        verifyNoInteractions(messages);
    }

    @Test
    void deniesHistoryWhenTheMemberAccountIsUnavailable() {
        when(groupRepository.hasMember(groupId, guest)).thenReturn(true);
        when(policy.fetchProfile(guest, TOKEN))
                .thenThrow(new OrderingException(401, "ACCOUNT_UNAVAILABLE", "User account is unavailable"));

        assertThatThrownBy(() -> chat.history(groupId, guest, TOKEN, null))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("ACCOUNT_UNAVAILABLE"));
        verifyNoInteractions(messages);
    }

    @Test
    void returnsRecentMessagesOldestFirstAndReadsFromTheCursor() {
        var first = withId(GroupChatMessage.member(groupId, host, "Priya", "Any suggestions?", NOW), 2L);
        var second = withId(GroupChatMessage.genie(groupId, 2L, "Have a look at the menu.", null, null, null, NOW), 3L);
        when(groupRepository.hasMember(groupId, guest)).thenReturn(true);
        when(messages.findTop50ByGroupCartIdOrderByIdDesc(groupId)).thenReturn(List.of(second, first));
        when(messages.findTop50ByGroupCartIdAndIdGreaterThanOrderByIdAsc(groupId, 2L)).thenReturn(List.of(second));

        assertThat(chat.history(groupId, guest, TOKEN, null))
                .extracting(GroupChatMessageResponse::getId).containsExactly(2L, 3L);
        assertThat(chat.history(groupId, guest, TOKEN, 2L))
                .extracting(GroupChatMessageResponse::getId).containsExactly(3L);
    }

    @Test
    void preventsOneMemberFromSpawningAReplyToAnotherMembersMessage() {
        when(groups.lock(groupId)).thenReturn(group());
        var memberMessage = withId(GroupChatMessage.member(groupId, host, "Priya", "Any suggestions?", NOW), 2L);
        when(messages.findByGroupCartIdAndId(groupId, 2L)).thenReturn(Optional.of(memberMessage));

        assertThatThrownBy(() -> chat.reply(groupId, guest, TOKEN, 2, "Try dosa.", null, null, null))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("GROUP_MESSAGE_NOT_FOUND"));
        verify(messages, never()).save(any(GroupChatMessage.class));
    }

    @Test
    void retryReturnsTheOriginalReplyWithoutChangingTheGroupCart() {
        GroupCart group = group();
        long revision = group.getRevision();
        when(groups.lock(groupId)).thenReturn(group);
        var source = withId(GroupChatMessage.member(groupId, host, "Priya", "Any suggestions?", NOW), 2L);
        var original = withId(GroupChatMessage.genie(groupId, 2L, "Try dosa.", guest, "D002", null, NOW), 3L);
        when(messages.findByGroupCartIdAndId(groupId, 2L)).thenReturn(Optional.of(source));
        when(messages.findByGroupCartIdAndReplyToId(groupId, 2L)).thenReturn(Optional.of(original));

        var reply = chat.reply(groupId, host, TOKEN, 2, "Try a different dish.", guest, "D003", null);

        assertThat(reply.getId()).isEqualTo(3L);
        assertThat(reply.getRecipientId()).isEqualTo(guest);
        assertThat(reply.getSuggestedDishId()).isEqualTo("D002");
        assertThat(reply.getSuggestedDishIds()).isNull();
        assertThat(group.getRevision()).isEqualTo(revision);
        assertThat(group.getItems()).isEmpty();
        verify(messages, never()).save(any(GroupChatMessage.class));
    }

    @Test
    void storesOrderedChoicesForTheRecipientWithoutChangingTheCart() {
        GroupCart group = group();
        long revision = group.getRevision();
        when(groups.lock(groupId)).thenReturn(group);
        var source = withId(GroupChatMessage.member(groupId, host, "Priya", "Suggest something for Riya.", NOW), 2L);
        when(messages.findByGroupCartIdAndId(groupId, 2L)).thenReturn(Optional.of(source));
        when(messages.save(any(GroupChatMessage.class))).thenAnswer(invocation -> withId(invocation.getArgument(0), 3L));

        var reply = chat.reply(groupId, host, TOKEN, 2, "Here are some options.", guest, null,
                List.of("D003", "D001", "D002"));

        assertThat(reply.getRecipientId()).isEqualTo(guest);
        assertThat(reply.getSuggestedDishId()).isNull();
        assertThat(reply.getSuggestedDishIds()).containsExactly("D003", "D001", "D002");
        assertThat(group.getRevision()).isEqualTo(revision);
        assertThat(group.getItems()).isEmpty();
    }

    @Test
    void rejectsDuplicateChoicesAndMixedSuggestionFields() {
        assertThatThrownBy(() -> chat.reply(groupId, host, TOKEN, 2, "Try these.", guest, null,
                List.of("D001", "D001")))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("INVALID_GROUP_DISH_CHOICES"));
        assertThatThrownBy(() -> chat.reply(groupId, host, TOKEN, 2, "Try these.", guest, "D003",
                List.of("D001", "D002")))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("INVALID_GROUP_DISH_CHOICES"));
        verifyNoInteractions(messages);
    }

    @Test
    void requiresAnAddressedMemberForDishChoices() {
        when(groups.lock(groupId)).thenReturn(group());
        var source = withId(GroupChatMessage.member(groupId, host, "Priya", "Any suggestions?", NOW), 2L);
        when(messages.findByGroupCartIdAndId(groupId, 2L)).thenReturn(Optional.of(source));

        assertThatThrownBy(() -> chat.reply(groupId, host, TOKEN, 2, "Try these.", null, null,
                List.of("D001", "D002")))
                .isInstanceOfSatisfying(OrderingException.class,
                        error -> assertThat(error.code()).isEqualTo("GROUP_REPLY_RECIPIENT_REQUIRED"));
        verify(messages, never()).save(any(GroupChatMessage.class));
    }

    @Test
    void keepsIndividualPoliciesAndUsesTheCurrentHostBudgetForGenieContext() {
        GroupCart group = group();
        when(groups.view(groupId, guest, TOKEN)).thenReturn(new GroupCartService.View(group, null));
        when(policy.fetchGroupPolicies(groupId, Set.of(host, guest), TOKEN)).thenReturn(Map.of(
                host, member(host, "Priya", "nonveg", Set.of("dairy"), 43000L),
                guest, member(guest, "Riya", "jain", Set.of("peanut"), 60000L)));

        GroupChatContext context = chat.context(groupId, guest, TOKEN);

        assertThat(context.getHostUserId()).isEqualTo(host);
        assertThat(context.getBudgetCap()).isEqualByComparingTo("430.00");
        assertThat(context.getMembers()).extracting(GroupChatContext.Member::getDisplayName)
                .containsExactlyInAnyOrder("Priya", "Riya");
        assertThat(context.getMembers()).filteredOn(member -> member.getUserId().equals(guest))
                .singleElement().satisfies(member -> {
                    assertThat(member.getDiet()).isEqualTo("jain");
                    assertThat(member.getAllergens()).containsExactly("peanut");
                });
    }

    private GroupCart group() {
        GroupCart group = new GroupCart(host, "R001", "Bengaluru", null, BigDecimal.ONE, BigDecimal.TEN,
                50000L, null, NOW);
        group.addMember(guest, NOW);
        return group;
    }

    private static GroupChatMessage withId(GroupChatMessage message, long id) {
        ReflectionTestUtils.setField(message, "id", id);
        return message;
    }

    private static GroupMemberPolicy member(UUID userId, String name, String diet, Set<String> allergens, long budget) {
        GroupMemberPolicy policy = new GroupMemberPolicy();
        policy.setUserId(userId);
        policy.setDisplayName(name);
        policy.setDiet(diet);
        policy.setAllergens(allergens);
        policy.setBudgetPaise(budget);
        return policy;
    }
}
