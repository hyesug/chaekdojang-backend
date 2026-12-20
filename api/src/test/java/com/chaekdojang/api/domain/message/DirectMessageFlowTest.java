package com.chaekdojang.api.domain.message;

import com.chaekdojang.api.domain.chat.ChatBlock;
import com.chaekdojang.api.domain.chat.ChatBlockRepository;
import com.chaekdojang.api.domain.message.dto.ConversationResponse;
import com.chaekdojang.api.domain.message.dto.ConversationSummary;
import com.chaekdojang.api.domain.message.dto.MessageSendRequest;
import com.chaekdojang.api.domain.user.User;
import com.chaekdojang.api.domain.user.UserRepository;
import com.chaekdojang.api.domain.user.UserService;
import com.chaekdojang.api.global.exception.CustomException;
import com.chaekdojang.api.global.exception.ErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DirectMessageFlowTest {

    @Autowired MockMvc mvc;
    @Autowired TransactionTemplate tx;
    @Autowired UserRepository users;
    @Autowired ChatBlockRepository blocks;
    @Autowired DirectMessageService service;
    @Autowired DirectMessageRepository messages;
    @Autowired UserService userService;
    @Autowired JdbcTemplate jdbc;

    Long alice;
    Long bob;
    Long carol;

    @BeforeEach
    void createUsers() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        alice = users.save(User.create("alice-" + suffix + "@test.com", "앨리스" + suffix, null)).getId();
        bob = users.save(User.create("bob-" + suffix + "@test.com", "밥" + suffix, null)).getId();
        carol = users.save(User.create("carol-" + suffix + "@test.com", "캐럴" + suffix, null)).getId();
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 보낸_쪽지는_받은_사람_쪽지함과_안읽은_수에_보이고_열면_읽음이_된다() {
        authenticate(alice);
        service.send(new MessageSendRequest(bob, "  안녕하세요  "));
        service.send(new MessageSendRequest(bob, "책 잘 읽었어요"));

        authenticate(bob);
        assertThat(service.getUnreadCount()).isEqualTo(2);
        List<ConversationSummary> inbox = service.getConversations();
        assertThat(inbox).hasSize(1);
        assertThat(inbox.get(0).partner().id()).isEqualTo(alice);
        assertThat(inbox.get(0).lastContent()).isEqualTo("책 잘 읽었어요");
        assertThat(inbox.get(0).lastMine()).isFalse();
        assertThat(inbox.get(0).unreadCount()).isEqualTo(2);

        ConversationResponse thread = service.getConversation(alice, null);
        assertThat(thread.messages()).extracting(m -> m.content())
                .containsExactly("안녕하세요", "책 잘 읽었어요");
        assertThat(thread.canSend()).isTrue();
        assertThat(service.getUnreadCount()).isZero();

        authenticate(alice);
        ConversationResponse mine = service.getConversation(bob, null);
        assertThat(mine.messages()).allMatch(m -> m.mine() && m.readAt() != null);
    }

    @Test
    void 쪽지함은_상대별로_묶이고_최근_대화가_먼저_온다() {
        authenticate(alice);
        service.send(new MessageSendRequest(bob, "밥에게"));
        service.send(new MessageSendRequest(carol, "캐럴에게"));

        List<ConversationSummary> inbox = service.getConversations();
        assertThat(inbox).extracting(s -> s.partner().id()).containsExactly(carol, bob);
        assertThat(inbox).allMatch(ConversationSummary::lastMine);
    }

    @Test
    void 지우기는_내_쪽에서만_사라지고_상대_쪽지함에는_남는다() {
        authenticate(alice);
        Long id = service.send(new MessageSendRequest(bob, "지울 쪽지")).id();
        service.delete(id);
        assertThat(service.getConversations()).isEmpty();

        authenticate(bob);
        assertThat(service.getConversation(alice, null).messages()).hasSize(1);
        service.deleteConversation(alice);
        assertThat(service.getConversations()).isEmpty();
        assertThat(service.getUnreadCount()).isZero();
        // 양쪽 모두 지웠으니 DB 에서도 완전히 사라진다
        assertThat(messages.findById(id)).isEmpty();
    }

    @Test
    void 한_통씩_양쪽이_모두_지우면_바로_완전히_삭제된다() {
        authenticate(alice);
        Long id = service.send(new MessageSendRequest(bob, "둘 다 지울 쪽지")).id();
        service.delete(id);
        assertThat(messages.findById(id)).isPresent();

        authenticate(bob);
        service.delete(id);
        assertThat(messages.findById(id)).isEmpty();
    }

    @Test
    void 보관_기간이_지난_쪽지는_정기_삭제로_사라진다() {
        authenticate(alice);
        Long old = service.send(new MessageSendRequest(bob, "오래된 쪽지")).id();
        Long fresh = service.send(new MessageSendRequest(bob, "최근 쪽지")).id();
        jdbc.update("UPDATE direct_messages SET created_at = ? WHERE id = ?",
                LocalDateTime.now().minusDays(366), old);

        int deleted = service.purgeExpired(365);

        assertThat(deleted).isGreaterThanOrEqualTo(1);
        assertThat(messages.findById(old)).isEmpty();
        assertThat(messages.findById(fresh)).isPresent();
    }

    @Test
    void 탈퇴하면_그_사람_쪽지함은_비고_상대도_지운_쪽지는_완전히_삭제된다() {
        authenticate(alice);
        Long kept = service.send(new MessageSendRequest(bob, "밥이 아직 안 지운 쪽지")).id();
        Long both = service.send(new MessageSendRequest(bob, "밥도 지운 쪽지")).id();
        authenticate(bob);
        service.delete(both);

        authenticate(alice);
        userService.deleteMe();

        assertThat(messages.findById(both)).isEmpty();
        assertThat(messages.findById(kept)).isPresent();
        authenticate(bob);
        ConversationSummary summary = service.getConversations().get(0);
        assertThat(summary.partner().deleted()).isTrue();
        assertThat(service.getConversation(alice, null).canSend()).isFalse();
    }

    @Test
    void 남의_쪽지는_지울_수_없다() {
        authenticate(alice);
        Long id = service.send(new MessageSendRequest(bob, "둘만의 쪽지")).id();

        authenticate(carol);
        assertThatThrownBy(() -> service.delete(id))
                .isInstanceOf(CustomException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.MESSAGE_NOT_FOUND);
    }

    @Test
    void 자기_자신이나_빈_쪽지는_보낼_수_없다() {
        authenticate(alice);
        assertThatThrownBy(() -> service.send(new MessageSendRequest(alice, "나에게")))
                .isInstanceOf(CustomException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.CANNOT_MESSAGE_SELF);
        assertThatThrownBy(() -> service.send(new MessageSendRequest(bob, "   ")))
                .isInstanceOf(CustomException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.MESSAGE_INVALID_CONTENT);
    }

    @Test
    void 차단_관계면_어느_쪽이든_보낼_수_없다() {
        tx.executeWithoutResult(status -> blocks.save(
                ChatBlock.of(users.findById(bob).orElseThrow(), users.findById(alice).orElseThrow())));

        authenticate(alice);
        assertThatThrownBy(() -> service.send(new MessageSendRequest(bob, "안녕")))
                .isInstanceOf(CustomException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.MESSAGE_BLOCKED);
        assertThat(service.getConversation(bob, null).canSend()).isFalse();

        authenticate(bob);
        ConversationResponse view = service.getConversation(alice, null);
        assertThat(view.blockedByMe()).isTrue();
        assertThat(view.canSend()).isFalse();
    }

    @Test
    void 탈퇴한_사용자에게는_보낼_수_없고_이름이_가려진다() {
        authenticate(alice);
        service.send(new MessageSendRequest(bob, "탈퇴 전 쪽지"));
        tx.executeWithoutResult(status -> users.findById(bob).orElseThrow().anonymizeForDeletion("deleted-" + bob));

        assertThatThrownBy(() -> service.send(new MessageSendRequest(bob, "탈퇴 후")))
                .isInstanceOf(CustomException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.USER_NOT_FOUND);
        ConversationSummary summary = service.getConversations().get(0);
        assertThat(summary.partner().deleted()).isTrue();
        assertThat(summary.partner().nickname()).isEqualTo("탈퇴한 사용자");
    }

    @Test
    void 일분에_너무_많이_보내면_막힌다() {
        authenticate(alice);
        for (int i = 0; i < DirectMessageService.SEND_LIMIT_PER_MINUTE; i++) {
            service.send(new MessageSendRequest(bob, "쪽지 " + i));
        }
        assertThatThrownBy(() -> service.send(new MessageSendRequest(bob, "하나 더")))
                .isInstanceOf(CustomException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.MESSAGE_RATE_LIMITED);
    }

    @Test
    void 대화는_50개씩_나눠_받는다() {
        authenticate(alice);
        for (int i = 0; i < DirectMessageService.PAGE_SIZE + 5; i++) {
            tx.executeWithoutResult(status -> {
                User a = users.findById(alice).orElseThrow();
                User b = users.findById(bob).orElseThrow();
                messages.save(DirectMessage.of(a, b, "쪽지"));
            });
        }
        ConversationResponse first = service.getConversation(bob, null);
        assertThat(first.messages()).hasSize(DirectMessageService.PAGE_SIZE);
        assertThat(first.hasMore()).isTrue();

        ConversationResponse older = service.getConversation(bob, first.messages().get(0).id());
        assertThat(older.messages()).hasSize(5);
        assertThat(older.hasMore()).isFalse();
    }

    @Test
    void 로그인하지_않으면_쪽지함을_볼_수_없다() throws Exception {
        mvc.perform(get("/api/messages/conversations").with(anonymous()))
                .andExpect(status().isUnauthorized());
    }

    private static void authenticate(Long id) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(id, null, List.of()));
    }
}
