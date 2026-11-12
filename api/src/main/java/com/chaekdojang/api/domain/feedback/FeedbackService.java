package com.chaekdojang.api.domain.feedback;

import com.chaekdojang.api.domain.feedback.dto.FeedbackCommentRequest;
import com.chaekdojang.api.domain.feedback.dto.FeedbackCommentResponse;
import com.chaekdojang.api.domain.feedback.dto.FeedbackConfigResponse;
import com.chaekdojang.api.domain.feedback.dto.FeedbackResult;
import com.chaekdojang.api.domain.feedback.dto.ProofreadCorrection;
import com.chaekdojang.api.domain.feedback.dto.ProofreadResponse;
import com.chaekdojang.api.domain.metrics.MetricEventRepository;
import com.chaekdojang.api.domain.metrics.MetricEventService;
import com.chaekdojang.api.global.exception.CustomException;
import com.chaekdojang.api.global.exception.ErrorCode;
import com.chaekdojang.api.global.security.SecurityUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
@Slf4j
public class FeedbackService {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final String PATH = "/write";

    private final FeedbackProperties properties;
    private final OpenAiFeedbackClient openAiFeedbackClient;
    private final MetricEventRepository metricEventRepository;
    private final MetricEventService metricEventService;

    public FeedbackConfigResponse getConfig() {
        return new FeedbackConfigResponse(
                properties.getMinChars(),
                properties.getMaxChars(),
                properties.getBoundaryMessage(),
                properties.getBetaApplyUrl() == null || properties.getBetaApplyUrl().isBlank()
                        ? null
                        : properties.getBetaApplyUrl(),
                properties.getMemberDailyLimit() > 0
        );
    }

    @Transactional
    public FeedbackCommentResponse createReviewComment(FeedbackCommentRequest request, String ip) {
        Long userId = SecurityUtils.getCurrentUserId();
        String content = request.content().trim();
        validateEnabled();
        validateContentLength(content);
        assertDailyLimit(userId);

        record("feedback_requested", request.sessionId(), ip, userId, Map.of("contentLength", content.length()));

        try {
            FeedbackResult feedback = openAiFeedbackClient.createFeedback(content);
            record("feedback_succeeded", request.sessionId(), ip, userId, Map.of(
                    "contentLength", content.length(),
                    "notReview", feedback.notReview()
            ));
            return FeedbackCommentResponse.of(
                    feedback,
                    properties.getMinChars(),
                    properties.getMaxChars(),
                    properties.getBoundaryMessage(),
                    properties.getBetaApplyUrl()
            );
        } catch (Exception e) {
            log.warn("feedback failed", e);
            record("feedback_failed", request.sessionId(), ip, userId, Map.of(
                    "contentLength", content.length(),
                    "reason", e.getClass().getSimpleName()
            ));
            throw new CustomException(ErrorCode.FEEDBACK_FAILED);
        }
    }

    @Transactional
    public ProofreadResponse proofread(FeedbackCommentRequest request, String ip) {
        Long userId = SecurityUtils.getCurrentUserId();
        String content = request.content().trim();
        if (!properties.isEnabled()) {
            throw new CustomException(ErrorCode.PROOFREAD_DISABLED);
        }
        if (content.length() < properties.getProofreadMinChars() || content.length() > properties.getMaxChars()) {
            throw new CustomException(ErrorCode.INVALID_REQUEST);
        }
        assertProofreadDailyLimit(userId);

        record("proofread_requested", request.sessionId(), ip, userId, Map.of("contentLength", content.length()));
        try {
            List<ProofreadCorrection> corrections = applicableCorrections(content, openAiFeedbackClient.proofread(content));
            record("proofread_succeeded", request.sessionId(), ip, userId, Map.of(
                    "contentLength", content.length(),
                    "corrections", corrections.size()
            ));
            return new ProofreadResponse(corrections);
        } catch (Exception e) {
            log.warn("proofread failed", e);
            record("proofread_failed", request.sessionId(), ip, userId, Map.of(
                    "contentLength", content.length(),
                    "reason", e.getClass().getSimpleName()
            ));
            throw new CustomException(ErrorCode.PROOFREAD_FAILED);
        }
    }

    /**
     * 화면이 그대로 바꿔 끼울 수 있는 교정만 남긴다 — 원문에 정확히 한 번 나오는 구간이고, 실제로 달라진 것.
     * 모델이 원문을 잘못 옮기거나 같은 구간이 여러 번 나오면 엉뚱한 곳을 고칠 수 있어 뺀다.
     */
    static List<ProofreadCorrection> applicableCorrections(String content, List<ProofreadCorrection> corrections) {
        if (corrections == null) {
            return List.of();
        }
        Set<String> seen = new HashSet<>();
        List<ProofreadCorrection> kept = new ArrayList<>();
        for (ProofreadCorrection c : corrections) {
            if (c == null || c.before() == null || c.after() == null || c.before().isEmpty()) continue;
            if (c.before().equals(c.after())) continue;
            int first = content.indexOf(c.before());
            if (first < 0 || content.indexOf(c.before(), first + 1) >= 0) continue;
            if (!seen.add(c.before())) continue;
            kept.add(c);
        }
        return kept;
    }

    private void assertProofreadDailyLimit(Long userId) {
        int limit = properties.getProofreadDailyLimit();
        if (limit <= 0) {
            return;
        }
        LocalDateTime todayStart = LocalDate.now(KST).atStartOfDay();
        long used = metricEventRepository.countByUserIdAndEventTypeAndCreatedAtGreaterThanEqual(
                userId, "proofread_succeeded", todayStart);
        if (used >= limit) {
            throw new CustomException(ErrorCode.PROOFREAD_LIMIT_EXCEEDED);
        }
    }

    private void validateEnabled() {
        if (!properties.isEnabled()) {
            throw new CustomException(ErrorCode.FEEDBACK_DISABLED);
        }
    }

    private void validateContentLength(String content) {
        int length = content.length();
        if (length < properties.getMinChars() || length > properties.getMaxChars()) {
            throw new CustomException(ErrorCode.INVALID_REQUEST);
        }
    }

    private void assertDailyLimit(Long userId) {
        int limit = properties.getMemberDailyLimit();
        if (limit <= 0) {
            return;
        }
        LocalDateTime todayStart = LocalDate.now(KST).atStartOfDay();
        long used = List.of("feedback_succeeded", "reflection_ai_succeeded",
                        "reading_group_ai_question_succeeded", "reading_group_ai_analysis_succeeded")
                .stream()
                .mapToLong(eventType -> metricEventRepository
                        .countByUserIdAndEventTypeAndCreatedAtGreaterThanEqual(
                                userId, eventType, todayStart))
                .sum();
        if (used >= limit) {
            throw new CustomException(ErrorCode.FEEDBACK_LIMIT_EXCEEDED);
        }
    }

    private void record(String eventType, String sessionId, String ip, Long userId, Map<String, Object> meta) {
        metricEventService.recordSystemEvent(eventType, sessionId, PATH, ip, userId, meta);
    }
}
