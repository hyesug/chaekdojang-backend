package com.chaekdojang.api.domain.admin.dto;

/** 유입 경로별 페이지 조회 수. 기간은 오늘(KST 0시부터)·최근 7일·최근 30일이다. */
public record AdminAnalyticsReferrerResponse(
        String label,
        long todayViews,
        long last7DaysViews,
        long last30DaysViews
) {
}
