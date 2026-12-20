package com.chaekdojang.api.domain.message;

import com.chaekdojang.api.domain.user.User;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 사용자끼리 주고받는 쪽지.
 * 지우기는 보낸 사람·받은 사람이 각자 자기 쪽에서만 숨긴다(상대 쪽지함에는 남는다).
 * 양쪽 모두 지우면 바로 완전히 삭제하고, 보낸 지 보관 기간(기본 1년)이 지나면 정기 작업이 완전히 삭제한다.
 * (개인정보처리방침 '보관과 삭제'의 쪽지 항목과 맞춰야 한다)
 */
@Entity
@Table(name = "direct_messages", indexes = {
        @Index(name = "idx_direct_messages_receiver", columnList = "receiver_id, created_at"),
        @Index(name = "idx_direct_messages_sender", columnList = "sender_id, created_at")
})
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DirectMessage {

    public static final int MAX_LENGTH = 1000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "sender_id", nullable = false)
    private User sender;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "receiver_id", nullable = false)
    private User receiver;

    @Column(nullable = false, length = MAX_LENGTH)
    private String content;

    private LocalDateTime readAt;

    private LocalDateTime senderDeletedAt;

    private LocalDateTime receiverDeletedAt;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    public static DirectMessage of(User sender, User receiver, String content) {
        DirectMessage message = new DirectMessage();
        message.sender = sender;
        message.receiver = receiver;
        message.content = content;
        message.createdAt = LocalDateTime.now();
        return message;
    }

    public boolean isSentBy(Long userId) {
        return sender.getId().equals(userId);
    }

    public boolean involves(Long userId) {
        return sender.getId().equals(userId) || receiver.getId().equals(userId);
    }

    public User partnerOf(Long userId) {
        return isSentBy(userId) ? receiver : sender;
    }

    public void markRead() {
        if (readAt == null) readAt = LocalDateTime.now();
    }

    public boolean isHiddenByBoth() {
        return senderDeletedAt != null && receiverDeletedAt != null;
    }

    public void hideFor(Long userId) {
        LocalDateTime now = LocalDateTime.now();
        if (sender.getId().equals(userId) && senderDeletedAt == null) senderDeletedAt = now;
        if (receiver.getId().equals(userId) && receiverDeletedAt == null) receiverDeletedAt = now;
    }
}
