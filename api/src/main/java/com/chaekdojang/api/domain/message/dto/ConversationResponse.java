package com.chaekdojang.api.domain.message.dto;

import java.util.List;

/**
 * 한 상대와의 쪽지 묶음. messages 는 오래된 것부터.
 * hasMore 면 가장 오래된 id 를 before 로 넘겨 이전 쪽지를 더 받는다.
 * blockedByMe: 내가 상대를 차단했는지, canSend: 지금 보낼 수 있는지(차단·탈퇴면 false).
 */
public record ConversationResponse(
        MessageUser partner,
        List<MessageResponse> messages,
        boolean hasMore,
        boolean blockedByMe,
        boolean canSend
) {}
