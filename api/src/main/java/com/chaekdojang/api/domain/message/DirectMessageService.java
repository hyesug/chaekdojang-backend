package com.chaekdojang.api.domain.message;

import com.chaekdojang.api.domain.chat.ChatBlockRepository;
import com.chaekdojang.api.domain.message.dto.*;
import com.chaekdojang.api.domain.user.User;
import com.chaekdojang.api.domain.user.UserRepository;
import com.chaekdojang.api.global.exception.CustomException;
import com.chaekdojang.api.global.exception.ErrorCode;
import com.chaekdojang.api.global.security.SecurityUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 사용자 간 쪽지.
 * 차단은 책 채팅과 같은 차단 목록(chat_blocks)을 쓴다 — 어느 쪽이 차단했든 주고받지 못한다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DirectMessageService {

    static final int PAGE_SIZE = 50;
    /** 쪽지함 목록을 만들 때 훑는 최근 쪽지 수 */
    static final int INBOX_SCAN = 1000;
    /** 1분에 보낼 수 있는 쪽지 수 (도배 방지) */
    static final int SEND_LIMIT_PER_MINUTE = 20;

    private final DirectMessageRepository messageRepository;
    private final UserRepository userRepository;
    private final ChatBlockRepository blockRepository;

    @Transactional
    public MessageResponse send(MessageSendRequest request) {
        Long senderId = SecurityUtils.getCurrentUserId();
        String content = normalize(request.content());
        if (senderId.equals(request.receiverId())) {
            throw new CustomException(ErrorCode.CANNOT_MESSAGE_SELF);
        }
        User sender = activeUser(senderId, ErrorCode.FORBIDDEN);
        User receiver = activeUser(request.receiverId(), ErrorCode.USER_NOT_FOUND);
        if (isBlockedBetween(senderId, receiver.getId())) {
            throw new CustomException(ErrorCode.MESSAGE_BLOCKED);
        }
        if (messageRepository.countBySenderIdAndCreatedAtAfter(senderId, LocalDateTime.now().minusMinutes(1))
                >= SEND_LIMIT_PER_MINUTE) {
            throw new CustomException(ErrorCode.MESSAGE_RATE_LIMITED);
        }
        DirectMessage saved = messageRepository.save(DirectMessage.of(sender, receiver, content));
        return MessageResponse.of(saved, senderId);
    }

    public List<ConversationSummary> getConversations() {
        Long userId = SecurityUtils.getCurrentUserId();
        List<DirectMessage> recent = messageRepository.findVisibleForUser(userId, PageRequest.of(0, INBOX_SCAN));

        // 최신순으로 훑으며 상대마다 첫 쪽지(=마지막 쪽지)와 안 읽은 수를 모은다
        Map<Long, DirectMessage> latest = new LinkedHashMap<>();
        Map<Long, Long> unread = new LinkedHashMap<>();
        for (DirectMessage message : recent) {
            Long partnerId = message.partnerOf(userId).getId();
            latest.putIfAbsent(partnerId, message);
            if (!message.isSentBy(userId) && message.getReadAt() == null) {
                unread.merge(partnerId, 1L, Long::sum);
            }
        }

        List<ConversationSummary> result = new ArrayList<>();
        latest.forEach((partnerId, message) -> result.add(new ConversationSummary(
                MessageUser.from(message.partnerOf(userId)),
                preview(message.getContent()),
                message.isSentBy(userId),
                message.getCreatedAt(),
                unread.getOrDefault(partnerId, 0L)
        )));
        return result;
    }

    /** 대화를 열면 상대가 보낸 쪽지를 읽음으로 바꾼다 */
    @Transactional
    public ConversationResponse getConversation(Long partnerId, Long beforeId) {
        Long userId = SecurityUtils.getCurrentUserId();
        User partner = userRepository.findById(partnerId)
                .orElseThrow(() -> new CustomException(ErrorCode.USER_NOT_FOUND));

        List<DirectMessage> page = messageRepository.findConversation(
                userId, partnerId, beforeId == null ? Long.MAX_VALUE : beforeId, PageRequest.of(0, PAGE_SIZE + 1));
        boolean hasMore = page.size() > PAGE_SIZE;
        List<DirectMessage> shown = hasMore ? page.subList(0, PAGE_SIZE) : page;

        if (beforeId == null) {
            messageRepository.markConversationRead(userId, partnerId, LocalDateTime.now());
        }

        List<MessageResponse> messages = shown.reversed().stream()
                .map(message -> MessageResponse.of(message, userId))
                .toList();
        boolean blockedByMe = blockRepository.existsByBlockerIdAndBlockedId(userId, partnerId);
        boolean canSend = !userId.equals(partnerId)
                && partner.getDeletedAt() == null
                && !isBlockedBetween(userId, partnerId);
        return new ConversationResponse(MessageUser.from(partner), messages, hasMore, blockedByMe, canSend);
    }

    public long getUnreadCount() {
        return messageRepository.countUnread(SecurityUtils.getCurrentUserId());
    }

    @Transactional
    public void delete(Long messageId) {
        Long userId = SecurityUtils.getCurrentUserId();
        DirectMessage message = messageRepository.findById(messageId)
                .filter(m -> m.involves(userId))
                .orElseThrow(() -> new CustomException(ErrorCode.MESSAGE_NOT_FOUND));
        message.hideFor(userId);
        // 안 읽은 채 지운 받은 쪽지가 안 읽은 수에 남지 않게 한다
        if (!message.isSentBy(userId)) message.markRead();
        // 상대도 이미 지웠으면 더 둘 이유가 없으므로 바로 완전히 삭제한다
        if (message.isHiddenByBoth()) messageRepository.delete(message);
    }

    @Transactional
    public void deleteConversation(Long partnerId) {
        Long userId = SecurityUtils.getCurrentUserId();
        LocalDateTime now = LocalDateTime.now();
        messageRepository.markConversationRead(userId, partnerId, now);
        messageRepository.hideSentInConversation(userId, partnerId, now);
        messageRepository.hideReceivedInConversation(userId, partnerId, now);
        messageRepository.purgeHiddenByBothFor(userId);
    }

    /** 회원 탈퇴: 그 사람 쪽 쪽지함을 모두 지우고, 상대도 지운 쪽지는 완전히 삭제한다 */
    @Transactional
    public void removeAllForWithdrawnUser(Long userId) {
        LocalDateTime now = LocalDateTime.now();
        messageRepository.hideAllSentBy(userId, now);
        messageRepository.hideAllReceivedBy(userId, now);
        messageRepository.purgeHiddenByBothFor(userId);
    }

    /** 정기 삭제: 양쪽 모두 지웠거나 보관 기간이 지난 쪽지를 완전히 삭제한다 */
    @Transactional
    public int purgeExpired(int retentionDays) {
        return messageRepository.purgeExpired(LocalDateTime.now().minusDays(retentionDays));
    }

    private User activeUser(Long id, ErrorCode missing) {
        return userRepository.findById(id)
                .filter(user -> user.getDeletedAt() == null)
                .orElseThrow(() -> new CustomException(missing));
    }

    private boolean isBlockedBetween(Long a, Long b) {
        return blockRepository.existsByBlockerIdAndBlockedIdOrBlockerIdAndBlockedId(a, b, b, a);
    }

    private static String normalize(String content) {
        String trimmed = content == null ? "" : content.strip();
        if (trimmed.isEmpty() || trimmed.length() > DirectMessage.MAX_LENGTH) {
            throw new CustomException(ErrorCode.MESSAGE_INVALID_CONTENT);
        }
        return trimmed;
    }

    private static String preview(String content) {
        String oneLine = content.replaceAll("\\s+", " ");
        return oneLine.length() > 80 ? oneLine.substring(0, 80) + "…" : oneLine;
    }
}
