package com.chaekdojang.api.domain.assistant.dto;

import com.chaekdojang.api.domain.assistant.AssistantScope;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 질문. 서버 설정의 최대 길이(max-question-chars)는 서비스에서 한 번 더 확인한다.
 * scope 가 없으면 MINE(내 독후감) — 범위를 보내지 않는 기존 화면과 호환된다.
 */
public record AssistantQuestionRequest(
        @NotBlank @Size(max = 2000) String question,
        AssistantScope scope
) {
    public AssistantScope scopeOrDefault() {
        return scope == null ? AssistantScope.MINE : scope;
    }
}
