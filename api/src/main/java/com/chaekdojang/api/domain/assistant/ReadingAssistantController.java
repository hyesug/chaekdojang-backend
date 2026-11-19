package com.chaekdojang.api.domain.assistant;

import com.chaekdojang.api.domain.assistant.dto.AiSearchOptOutRequest;
import com.chaekdojang.api.domain.assistant.dto.AssistantAnswerResponse;
import com.chaekdojang.api.domain.assistant.dto.AssistantQuestionRequest;
import com.chaekdojang.api.domain.assistant.dto.AssistantStatusResponse;
import com.chaekdojang.api.global.response.ApiResponse;
import com.chaekdojang.api.global.security.SecurityUtils;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * AI 독서 도우미 API. /api/reading-assistant/** 는 SecurityConfig 의 anyRequest().authenticated() 로 로그인이 필요하다.
 * 사용자 id 는 요청에서 받지 않고 로그인 정보에서만 꺼낸다.
 */
@RestController
@RequestMapping("/api/reading-assistant")
@RequiredArgsConstructor
public class ReadingAssistantController {

    private final ReadingAssistantService assistantService;

    @Operation(summary = "도우미 상태", description = "켜짐 여부, 독후감 정리(색인) 진행 상황, 오늘 사용 횟수")
    @GetMapping("/status")
    public ApiResponse<AssistantStatusResponse> status() {
        return ApiResponse.ok(assistantService.status(SecurityUtils.getCurrentUserId()));
    }

    @Operation(summary = "도우미 켜기", description = "켜면 내 독후감을 AI 검색용으로 정리하기 시작합니다(외부 AI 서비스로 전송).")
    @PostMapping("/activation")
    public ApiResponse<AssistantStatusResponse> activate() {
        return ApiResponse.ok(assistantService.activate(SecurityUtils.getCurrentUserId()));
    }

    @Operation(summary = "도우미 끄기", description = "정리해 둔 내 독후감 사본(청크·벡터)을 바로 지웁니다.")
    @DeleteMapping("/activation")
    public ApiResponse<AssistantStatusResponse> deactivate() {
        return ApiResponse.ok(assistantService.deactivate(SecurityUtils.getCurrentUserId()));
    }

    @Operation(summary = "전체 검색 안내 확인",
            description = "질문 내용과 공개 독후감 발췌가 외부 AI 서비스로 전송된다는 안내를 확인합니다(한 번만).")
    @PostMapping("/notice")
    public ApiResponse<AssistantStatusResponse> acknowledgeNotice() {
        return ApiResponse.ok(assistantService.acknowledgeNotice(SecurityUtils.getCurrentUserId()));
    }

    @Operation(summary = "AI 검색 제외 설정", description = "내 공개 독후감을 다른 사람의 AI 도우미 검색에서 빼거나 넣습니다.")
    @PutMapping("/ai-search")
    public ApiResponse<AssistantStatusResponse> setAiSearchOptOut(@RequestBody @Valid AiSearchOptOutRequest request) {
        return ApiResponse.ok(assistantService.setAiSearchOptOut(SecurityUtils.getCurrentUserId(), request.optOut()));
    }

    @Operation(summary = "도우미에 질문",
            description = "scope=ALL 이면 책도장 공개 독후감 전체에서, MINE(기본)이면 내 독후감에서 찾아 근거 번호와 함께 답합니다.")
    @PostMapping("/questions")
    public ApiResponse<AssistantAnswerResponse> ask(@RequestBody @Valid AssistantQuestionRequest request) {
        return ApiResponse.ok(assistantService.ask(
                SecurityUtils.getCurrentUserId(), request.question(), request.scopeOrDefault()));
    }
}
