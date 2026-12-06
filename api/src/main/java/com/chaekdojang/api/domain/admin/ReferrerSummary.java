package com.chaekdojang.api.domain.admin;

import com.chaekdojang.api.domain.admin.dto.AdminAnalyticsReferrerResponse;
import com.chaekdojang.api.domain.metrics.MetricEvent;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 페이지 조회 이벤트를 {@link ReferrerLabels} 라벨별로 모두 센다. 상위 몇 개로 자르지 않는다. */
final class ReferrerSummary {

    private ReferrerSummary() {
    }

    static List<AdminAnalyticsReferrerResponse> of(List<MetricEvent> events, LocalDateTime startOfToday, LocalDateTime now) {
        LocalDateTime weekStart = now.minusDays(7);
        LocalDateTime monthStart = now.minusDays(30);
        Map<String, long[]> counts = new LinkedHashMap<>();
        for (MetricEvent event : events) {
            if (!"page_view".equals(event.getEventType())) continue;
            LocalDateTime at = event.getCreatedAt();
            if (at == null || at.isBefore(monthStart)) continue;
            long[] count = counts.computeIfAbsent(ReferrerLabels.of(event.getReferrer()), key -> new long[3]);
            count[2]++;
            if (!at.isBefore(weekStart)) count[1]++;
            if (!at.isBefore(startOfToday)) count[0]++;
        }
        return counts.entrySet().stream()
                .map(entry -> new AdminAnalyticsReferrerResponse(
                        entry.getKey(), entry.getValue()[0], entry.getValue()[1], entry.getValue()[2]))
                .sorted(Comparator.comparing(AdminAnalyticsReferrerResponse::todayViews).reversed()
                        .thenComparing(AdminAnalyticsReferrerResponse::last30DaysViews, Comparator.reverseOrder())
                        .thenComparing(AdminAnalyticsReferrerResponse::label))
                .toList();
    }
}
