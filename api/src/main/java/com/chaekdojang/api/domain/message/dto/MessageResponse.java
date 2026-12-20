package com.chaekdojang.api.domain.message.dto;

import com.chaekdojang.api.domain.message.DirectMessage;

import java.time.LocalDateTime;

public record MessageResponse(
        Long id,
        boolean mine,
        String content,
        LocalDateTime createdAt,
        LocalDateTime readAt
) {
    public static MessageResponse of(DirectMessage message, Long viewerId) {
        return new MessageResponse(
                message.getId(),
                message.isSentBy(viewerId),
                message.getContent(),
                message.getCreatedAt(),
                message.getReadAt()
        );
    }
}
