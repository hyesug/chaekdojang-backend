package com.chaekdojang.api.domain.assistant.dto;

/**
 * 도우미 상태. available 은 서버 설정(스위치·키)으로 지금 쓸 수 있는지, activated 는 이 사용자가 켰는지다.
 * 색인 수는 켠 사용자에게만 의미가 있다(끈 사용자는 indexed·pending·failed 가 0).
 */
public record AssistantStatusResponse(
        boolean available,
        boolean activated,
        long totalReviews,
        long indexedReviews,
        long pendingReviews,
        long failedReviews,
        int dailyLimit,
        int usedToday,
        int maxQuestionChars
) {}
