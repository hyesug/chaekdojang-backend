package com.chaekdojang.api.domain.message;

import com.chaekdojang.api.domain.message.dto.*;
import com.chaekdojang.api.global.response.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Tag(name = "쪽지", description = "사용자끼리 쪽지 주고받기")
@RestController
@RequestMapping("/api/messages")
@RequiredArgsConstructor
public class DirectMessageController {

    private final DirectMessageService messageService;

    @Operation(summary = "쪽지 보내기", description = "JWT 필요. 1~1000자, 차단 관계면 403.")
    @PostMapping
    public ApiResponse<MessageResponse> send(@RequestBody @Valid MessageSendRequest request) {
        return ApiResponse.ok(messageService.send(request));
    }

    @Operation(summary = "쪽지함", description = "상대별 마지막 쪽지와 안 읽은 수, 최신순. JWT 필요.")
    @GetMapping("/conversations")
    public ApiResponse<List<ConversationSummary>> getConversations() {
        return ApiResponse.ok(messageService.getConversations());
    }

    @Operation(summary = "한 상대와의 쪽지", description = "오래된 것부터 50개. before 로 이전 쪽지. 열면 받은 쪽지를 읽음 처리. JWT 필요.")
    @GetMapping("/conversations/{userId}")
    public ApiResponse<ConversationResponse> getConversation(@PathVariable Long userId,
                                                             @RequestParam(required = false) Long before) {
        return ApiResponse.ok(messageService.getConversation(userId, before));
    }

    @Operation(summary = "안 읽은 쪽지 수", description = "JWT 필요.")
    @GetMapping("/unread-count")
    public ApiResponse<Long> getUnreadCount() {
        return ApiResponse.ok(messageService.getUnreadCount());
    }

    @Operation(summary = "쪽지 지우기", description = "내 쪽에서만 지운다. JWT 필요.")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        messageService.delete(id);
        return ApiResponse.ok();
    }

    @Operation(summary = "대화 지우기", description = "한 상대와의 쪽지를 내 쪽에서만 모두 지운다. JWT 필요.")
    @DeleteMapping("/conversations/{userId}")
    public ApiResponse<Void> deleteConversation(@PathVariable Long userId) {
        messageService.deleteConversation(userId);
        return ApiResponse.ok();
    }
}
