package com.chaekdojang.api.domain.assistant.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 질문. 서버 설정의 최대 길이(max-question-chars)는 서비스에서 한 번 더 확인한다. */
public record AssistantQuestionRequest(
        @NotBlank @Size(max = 2000) String question
) {}
