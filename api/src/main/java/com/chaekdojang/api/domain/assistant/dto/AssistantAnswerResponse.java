package com.chaekdojang.api.domain.assistant.dto;

import com.chaekdojang.api.domain.assistant.AssistantAnswerStatus;

import java.time.LocalDate;
import java.util.List;

/**
 * 답변. sources 는 질문과 가까운 순서의 독후감 발췌이고, cited 가 true 인 것이 답변의 근거다.
 * partialIndex 가 true 면 아직 정리 중인 독후감이 있어 일부만 찾아본 결과다.
 */
public record AssistantAnswerResponse(
        AssistantAnswerStatus status,
        String answer,
        List<Source> sources,
        boolean partialIndex,
        int remainingToday
) {
    public record Source(
            int number,
            Long reviewId,
            String bookTitle,
            String bookAuthor,
            int rating,
            LocalDate writtenOn,
            String excerpt,
            double similarity,
            boolean cited
    ) {}
}
