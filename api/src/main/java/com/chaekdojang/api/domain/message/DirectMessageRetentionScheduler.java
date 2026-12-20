package com.chaekdojang.api.domain.message;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 쪽지 정기 삭제. 보낸 지 보관 기간(기본 365일)이 지났거나 양쪽 모두 지운 쪽지를 완전히 삭제한다.
 * 기간을 바꾸면 개인정보처리방침 '보관과 삭제'의 쪽지 항목도 함께 고쳐야 한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DirectMessageRetentionScheduler {

    private final DirectMessageService messageService;

    @Value("${app.message.retention-days:365}")
    private int retentionDays;

    @Scheduled(cron = "0 40 4 * * *", zone = "Asia/Seoul")
    public void purgeExpiredMessages() {
        if (retentionDays <= 0) return;
        int deleted = messageService.purgeExpired(retentionDays);
        if (deleted > 0) {
            log.info("Deleted {} direct messages (older than {} days or deleted by both).", deleted, retentionDays);
        }
    }
}
