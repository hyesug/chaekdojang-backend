package com.chaekdojang.api.domain.admin;

import com.chaekdojang.api.domain.admin.dto.AdminAnalyticsReferrerResponse;
import com.chaekdojang.api.domain.metrics.MetricEvent;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReferrerSummaryTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 6, 15, 0);
    private static final LocalDateTime START_OF_TODAY = NOW.toLocalDate().atStartOfDay();

    @Test
    void countsEveryLabelByPeriodWithoutCuttingToTopFive() {
        List<MetricEvent> events = List.of(
                pageView("https://chatgpt.com/", NOW.minusHours(1)),
                pageView("https://chatgpt.com/", NOW.minusDays(3)),
                pageView("https://gemini.google.com/app", NOW.minusDays(10)),
                pageView("https://www.google.com/", NOW.minusHours(2)),
                pageView(null, NOW.minusHours(3)),
                pageView("https://perplexity.ai/", NOW.minusHours(4)),
                pageView("https://claude.ai/", NOW.minusHours(5)),
                pageView("https://copilot.microsoft.com/", NOW.minusHours(6)),
                pageView("https://www.bing.com/", NOW.minusHours(7)));

        List<AdminAnalyticsReferrerResponse> result = ReferrerSummary.of(events, START_OF_TODAY, NOW);

        assertThat(result).hasSize(8);
        assertThat(find(result, "ChatGPT")).isEqualTo(new AdminAnalyticsReferrerResponse("ChatGPT", 1, 2, 2));
        assertThat(find(result, "Gemini")).isEqualTo(new AdminAnalyticsReferrerResponse("Gemini", 0, 0, 1));
        assertThat(find(result, "구글")).isEqualTo(new AdminAnalyticsReferrerResponse("구글", 1, 1, 1));
        assertThat(find(result, "직접 방문").todayViews()).isEqualTo(1);
        assertThat(result.get(result.size() - 1).label()).isEqualTo("Gemini");
    }

    @Test
    void ignoresOtherEventsAndOldViews() {
        List<MetricEvent> events = new ArrayList<>();
        events.add(event("heartbeat", "https://chatgpt.com/", NOW.minusHours(1)));
        events.add(pageView("https://chatgpt.com/", NOW.minusDays(31)));

        assertThat(ReferrerSummary.of(events, START_OF_TODAY, NOW)).isEmpty();
    }

    private static AdminAnalyticsReferrerResponse find(List<AdminAnalyticsReferrerResponse> result, String label) {
        return result.stream().filter(item -> item.label().equals(label)).findFirst().orElseThrow();
    }

    private static MetricEvent pageView(String referrer, LocalDateTime at) {
        return event("page_view", referrer, at);
    }

    private static MetricEvent event(String type, String referrer, LocalDateTime at) {
        MetricEvent event = MetricEvent.builder().eventType(type).path("/").referrer(referrer).build();
        ReflectionTestUtils.setField(event, "createdAt", at);
        return event;
    }
}
