package com.chaekdojang.api.domain.message.dto;

import java.time.LocalDateTime;

/** 쪽지함 한 줄: 상대 한 명과의 마지막 쪽지와 안 읽은 수 */
public record ConversationSummary(
        MessageUser partner,
        String lastContent,
        boolean lastMine,
        LocalDateTime lastAt,
        long unreadCount
) {}
