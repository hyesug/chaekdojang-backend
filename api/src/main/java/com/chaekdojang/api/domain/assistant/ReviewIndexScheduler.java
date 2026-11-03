package com.chaekdojang.api.domain.assistant;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 도우미 색인을 주기적으로 맞춘다. fixedDelay 라 앞 실행이 끝나야 다음이 돈다(한 서버 안에서 겹치지 않음). */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewIndexScheduler {

    private final ReviewIndexer indexer;
    private final ReadingAssistantProperties properties;

    @Scheduled(
            initialDelayString = "${app.reading-assistant.index-initial-delay-ms:30000}",
            fixedDelayString = "${app.reading-assistant.index-delay-ms:15000}")
    public void reconcile() {
        if (!properties.isEnabled() || !properties.isSchedulerEnabled()) return;
        try {
            indexer.runOnce();
        } catch (RuntimeException e) {
            log.warn("reading-assistant index run failed: {}", e.getClass().getSimpleName(), e);
        }
    }
}
