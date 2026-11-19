package com.chaekdojang.api.domain.assistant.dto;

/**
 * 도우미 상태. available 은 서버 설정(스위치·키)으로 내 독후감 검색을 쓸 수 있는지, activated 는 이 사용자가 켰는지다.
 * 색인 수는 켠 사용자에게만 의미가 있다(끈 사용자는 indexed·pending·failed 가 0).
 *
 * <p>globalAvailable 은 공개 독후감 전체 검색을 쓸 수 있는지, noticeAcknowledged 는 전체 검색 전송 안내를 확인했는지,
 * globalIndexedReviews 는 전체 검색에서 찾을 수 있는 공개 독후감 수, aiSearchOptOut 은 내 공개 독후감을
 * 다른 사람의 AI 검색에서 뺐는지다.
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
        int maxQuestionChars,
        boolean globalAvailable,
        boolean noticeAcknowledged,
        long globalIndexedReviews,
        boolean aiSearchOptOut
) {}
