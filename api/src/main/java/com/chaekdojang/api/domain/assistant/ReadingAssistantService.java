package com.chaekdojang.api.domain.assistant;

import com.chaekdojang.api.domain.assistant.AssistantAnswerParser.Parsed;
import com.chaekdojang.api.domain.assistant.AssistantQueryStore.QueryRecord;
import com.chaekdojang.api.domain.assistant.ReviewIndexStore.ChunkHit;
import com.chaekdojang.api.domain.assistant.ReviewIndexStore.IndexCounts;
import com.chaekdojang.api.domain.assistant.dto.AssistantAnswerResponse;
import com.chaekdojang.api.domain.assistant.dto.AssistantStatusResponse;
import com.chaekdojang.api.domain.review.ai.ReviewAiSummaryProperties;
import com.chaekdojang.api.global.exception.CustomException;
import com.chaekdojang.api.global.exception.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * AI 독서 도우미: 질문 → 질문 임베딩 → 청크 검색 → (가까운 게 없으면 여기서 끝) → 근거 번호를 붙인 답변 생성 → 번호 검증.
 *
 * <p>검색 범위는 둘이다. MINE 은 내 청크만(도우미를 켠 사용자), ALL 은 책도장의 공개 독후감 전체다(전송 안내 확인 필요).
 * userId 는 컨트롤러가 로그인 정보에서만 꺼내 넘긴다. 외부 AI 호출은 트랜잭션 밖에서 하고,
 * 성공·실패 모두 토큰·비용·지연을 기록한다(질문 원문은 기록하지 않는다).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReadingAssistantService {

    static final String NO_REVIEWS_MESSAGE = "아직 쓴 독후감이 없어요. 독후감을 쓰면 도우미가 함께 찾아볼게요.";
    static final String INDEXING_MESSAGE = "독후감을 정리하는 중이에요. 잠시 후 다시 물어봐 주세요.";
    static final String NO_RELEVANT_MESSAGE =
            "질문과 관련된 독후감을 찾지 못했어요. 책 제목이나 기억나는 장면을 넣어 다시 물어봐 주세요.";
    static final String NO_RELEVANT_GLOBAL_MESSAGE =
            "질문과 관련된 독후감을 찾지 못했어요. 책 제목이나 주제를 넣어 다시 물어봐 주세요.";
    static final String UNGROUNDED_MESSAGE =
            "독후감에서 근거를 찾지 못해 답을 드리기 어려워요. 질문을 조금 더 구체적으로 해 주세요.";
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final int EXCERPT_CHARS = 300;

    private final ReviewIndexStore indexStore;
    private final AssistantQueryStore queryStore;
    private final OpenAiEmbeddingClient embeddingClient;
    private final OpenAiResponsesClient responsesClient;
    private final ReadingAssistantProperties properties;
    private final ReviewAiSummaryProperties openAi;
    private final ObjectMapper objectMapper;

    public AssistantStatusResponse status(long userId) {
        boolean activated = indexStore.isActivated(userId);
        IndexCounts counts = counts(userId);
        boolean globalAvailable = isGlobalAvailable();
        return new AssistantStatusResponse(
                isAvailable(), activated, counts.totalReviews(),
                activated ? counts.indexedReviews() : 0,
                activated ? counts.pendingReviews() : 0,
                activated ? counts.failedReviews() : 0,
                properties.getDailyQuestionLimit(), usedToday(userId), properties.getMaxQuestionChars(),
                globalAvailable, indexStore.isNoticeAcknowledged(userId),
                globalAvailable ? indexStore.countGlobalIndexed(properties.getEmbeddingModel()) : 0,
                indexStore.isAiSearchOptOut(userId));
    }

    @Transactional
    public AssistantStatusResponse activate(long userId) {
        if (!isAvailable()) throw new CustomException(ErrorCode.READING_ASSISTANT_UNAVAILABLE);
        indexStore.activate(userId);
        return status(userId);
    }

    /** 끄기는 기능이 꺼져 있어도 언제나 된다 — 전체 검색 대상이 아닌 내 독후감 사본을 바로 지운다. */
    @Transactional
    public AssistantStatusResponse deactivate(long userId) {
        indexStore.deactivate(userId, properties.isGlobalEnabled());
        return status(userId);
    }

    /** 전체 검색 전송 안내 확인. 질문 내용과 공개 독후감 발췌가 외부 AI 서비스로 간다는 안내다. */
    @Transactional
    public AssistantStatusResponse acknowledgeNotice(long userId) {
        indexStore.acknowledgeNotice(userId);
        return status(userId);
    }

    /** 내 공개 독후감을 다른 사람의 AI 검색에서 빼거나 넣는다. 기능이 꺼져 있어도 언제나 바꿀 수 있다. */
    @Transactional
    public AssistantStatusResponse setAiSearchOptOut(long userId, boolean optOut) {
        indexStore.setAiSearchOptOut(userId, optOut, properties.isGlobalEnabled());
        return status(userId);
    }

    public AssistantAnswerResponse ask(long userId, String rawQuestion, AssistantScope scope) {
        boolean global = scope == AssistantScope.ALL;
        if (global) {
            if (!isGlobalAvailable()) throw new CustomException(ErrorCode.READING_ASSISTANT_UNAVAILABLE);
            if (!indexStore.isNoticeAcknowledged(userId)) {
                throw new CustomException(ErrorCode.READING_ASSISTANT_NOTICE_REQUIRED);
            }
        } else {
            if (!isAvailable()) throw new CustomException(ErrorCode.READING_ASSISTANT_UNAVAILABLE);
            if (!indexStore.isActivated(userId)) throw new CustomException(ErrorCode.READING_ASSISTANT_NOT_ACTIVATED);
        }
        String question = rawQuestion == null ? "" : rawQuestion.strip();
        if (question.isEmpty() || question.length() > properties.getMaxQuestionChars()) {
            throw new CustomException(ErrorCode.READING_ASSISTANT_INVALID_QUESTION);
        }
        int limit = properties.getDailyQuestionLimit();
        int used = usedToday(userId);
        if (limit > 0 && used >= limit) throw new CustomException(ErrorCode.READING_ASSISTANT_LIMIT_EXCEEDED);

        boolean partialIndex;
        if (global) {
            if (indexStore.countGlobalIndexed(properties.getEmbeddingModel()) == 0) {
                return new AssistantAnswerResponse(AssistantAnswerStatus.INDEXING, INDEXING_MESSAGE,
                        List.of(), true, remaining(limit, used));
            }
            partialIndex = false;
        } else {
            IndexCounts counts = counts(userId);
            if (counts.indexedReviews() == 0) {
                boolean noReviews = counts.totalReviews() == 0;
                return new AssistantAnswerResponse(
                        noReviews ? AssistantAnswerStatus.NO_REVIEWS : AssistantAnswerStatus.INDEXING,
                        noReviews ? NO_REVIEWS_MESSAGE : INDEXING_MESSAGE,
                        List.of(), !noReviews, remaining(limit, used));
            }
            partialIndex = counts.pendingReviews() > 0;
        }

        Attempt attempt = new Attempt(userId, question.length(), scope,
                global ? AssistantPrompt.GLOBAL_VERSION : AssistantPrompt.VERSION);
        try {
            EmbeddingResult questionEmbedding = embeddingClient.embed(List.of(question));
            attempt.embeddingTokens = questionEmbedding.inputTokens();
            float[] vector = questionEmbedding.vectors().get(0);
            List<ChunkHit> hits = global
                    ? diversify(indexStore.searchPublic(vector, Math.max(1, properties.getGlobalCandidatePool())))
                    : indexStore.search(userId, vector, Math.max(1, properties.getRetrievalTopK()));
            attempt.retrievalMs = attempt.elapsedMs();
            attempt.topSimilarity = hits.isEmpty() ? null : hits.get(0).similarity();
            List<ChunkHit> relevant = hits.stream()
                    .filter(hit -> hit.similarity() >= properties.getMinSimilarity())
                    .toList();
            attempt.retrievedCount = relevant.size();
            if (relevant.isEmpty()) {
                record(attempt, AssistantAnswerStatus.NO_RELEVANT_REVIEWS, null);
                return new AssistantAnswerResponse(AssistantAnswerStatus.NO_RELEVANT_REVIEWS,
                        global ? NO_RELEVANT_GLOBAL_MESSAGE : NO_RELEVANT_MESSAGE,
                        List.of(), partialIndex, remaining(limit, used + 1));
            }

            long generationStarted = System.nanoTime();
            LlmResult llm = responsesClient.generate(
                    global ? AssistantPrompt.GLOBAL_SYSTEM : AssistantPrompt.SYSTEM,
                    AssistantPrompt.userInput(question, relevant),
                    AssistantPrompt.SCHEMA_NAME, AssistantPrompt.schema(), properties.getMaxOutputTokens());
            attempt.generationMs = (System.nanoTime() - generationStarted) / 1_000_000;
            attempt.chatModel = llm.model();
            attempt.inputTokens = llm.inputTokens();
            attempt.outputTokens = llm.outputTokens();
            Parsed parsed = AssistantAnswerParser.parse(objectMapper, llm.text(), relevant.size());

            AssistantAnswerStatus status;
            String answer;
            List<Integer> cited;
            if (parsed.answerable() && !parsed.citedSources().isEmpty()) {
                status = AssistantAnswerStatus.ANSWERED;
                answer = parsed.answer();
                cited = parsed.citedSources();
            } else {
                // 답할 수 없다고 했거나, 답했지만 근거 번호가 없으면 근거 없는 답변으로 보고 내보내지 않는다
                status = AssistantAnswerStatus.NO_ANSWER;
                answer = parsed.answerable() ? UNGROUNDED_MESSAGE : stripCitations(parsed.answer());
                cited = List.of();
            }
            attempt.citedCount = cited.size();
            record(attempt, status, null);
            return new AssistantAnswerResponse(status, answer, sources(userId, relevant, cited), partialIndex,
                    remaining(limit, used + 1));
        } catch (AiCallException e) {
            record(attempt, AssistantAnswerStatus.FAILED, e.getReason().name());
            log.warn("reading-assistant answer failed: userId={} scope={} reason={}", userId, scope, e.getReason());
            throw new CustomException(switch (e.getReason()) {
                case TIMEOUT -> ErrorCode.READING_ASSISTANT_TIMEOUT;
                case NOT_CONFIGURED -> ErrorCode.READING_ASSISTANT_UNAVAILABLE;
                default -> ErrorCode.READING_ASSISTANT_FAILED;
            });
        }
    }

    /**
     * 전체 검색 결과를 가까운 순서대로 보며, 독후감 1편에서는 청크 1개, 작성자 1명에서는 글 몇 편까지만 고른다.
     * 글을 많이 쓴 한두 사람이 근거를 다 차지하지 않게 한다.
     */
    List<ChunkHit> diversify(List<ChunkHit> candidates) {
        int topK = Math.max(1, properties.getGlobalTopK());
        int perAuthor = Math.max(1, properties.getGlobalMaxReviewsPerAuthor());
        Set<Long> reviews = new HashSet<>();
        Map<Long, Integer> byAuthor = new HashMap<>();
        List<ChunkHit> picked = new ArrayList<>(topK);
        for (ChunkHit hit : candidates) {
            if (picked.size() >= topK) break;
            if (reviews.contains(hit.reviewId())) continue;
            if (byAuthor.getOrDefault(hit.authorId(), 0) >= perAuthor) continue;
            reviews.add(hit.reviewId());
            byAuthor.merge(hit.authorId(), 1, Integer::sum);
            picked.add(hit);
        }
        return picked;
    }

    private boolean isAvailable() {
        return properties.isEnabled() && openAi.getApiKey() != null && !openAi.getApiKey().isBlank();
    }

    private boolean isGlobalAvailable() {
        return isAvailable() && properties.isGlobalEnabled();
    }

    private IndexCounts counts(long userId) {
        return indexStore.countsForUser(userId, properties.getEmbeddingModel(),
                properties.getChunkMaxChars(), properties.getMaxIndexFailures());
    }

    /** 오늘(한국 시간 0시부터) 센 질문 수(두 범위 합계). 기록 시각은 서버 시간대로 저장되므로 0시를 서버 시간대로 바꿔 비교한다. */
    private int usedToday(long userId) {
        LocalDateTime todayStart = ZonedDateTime.now(KST).toLocalDate().atStartOfDay(KST)
                .withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        return queryStore.countSince(userId, AssistantAnswerStatus.COUNTED, todayStart);
    }

    private int remaining(int limit, int used) {
        return limit <= 0 ? -1 : Math.max(0, limit - used);
    }

    private List<AssistantAnswerResponse.Source> sources(long userId, List<ChunkHit> hits, List<Integer> cited) {
        List<AssistantAnswerResponse.Source> sources = new ArrayList<>(hits.size());
        for (int i = 0; i < hits.size(); i++) {
            ChunkHit hit = hits.get(i);
            sources.add(new AssistantAnswerResponse.Source(
                    i + 1, hit.reviewId(), hit.bookTitle(), hit.bookAuthor(), hit.rating(),
                    hit.writtenAt().toLocalDate(), excerpt(hit.content()),
                    Math.round(hit.similarity() * 1000) / 1000.0, cited.contains(i + 1),
                    hit.authorNickname(), hit.authorId() == userId));
        }
        return sources;
    }

    private String excerpt(String content) {
        String text = content.strip();
        if (text.length() <= EXCERPT_CHARS) return text;
        int end = EXCERPT_CHARS;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end).strip() + "…";
    }

    private String stripCitations(String answer) {
        return answer.replaceAll("\\s*\\[\\d{1,3}]", "").strip();
    }

    private void record(Attempt attempt, AssistantAnswerStatus status, String errorType) {
        try {
            queryStore.insert(new QueryRecord(
                    attempt.userId, status, attempt.questionChars, attempt.retrievedCount, attempt.citedCount,
                    attempt.topSimilarity, properties.getEmbeddingModel(), attempt.chatModel, attempt.promptVersion,
                    attempt.embeddingTokens, attempt.inputTokens, attempt.outputTokens, estimatedCost(attempt),
                    attempt.retrievalMs, attempt.generationMs, attempt.elapsedMs(), errorType, attempt.scope));
        } catch (RuntimeException e) {
            // 기록 실패로 사용자 응답까지 실패시키지 않는다
            log.warn("reading-assistant usage record failed: {}", e.getClass().getSimpleName());
        }
    }

    private BigDecimal estimatedCost(Attempt attempt) {
        double usd = attempt.embeddingTokens * properties.getEmbeddingCostPerMillionTokens()
                + attempt.inputTokens * properties.getChatInputCostPerMillionTokens()
                + attempt.outputTokens * properties.getChatOutputCostPerMillionTokens();
        return BigDecimal.valueOf(usd).divide(BigDecimal.valueOf(1_000_000), 8, RoundingMode.HALF_UP);
    }

    /** 질문 한 번의 측정값을 모은다. */
    private static final class Attempt {
        private final long userId;
        private final int questionChars;
        private final AssistantScope scope;
        private final String promptVersion;
        private final long startedNanos = System.nanoTime();
        private long embeddingTokens;
        private long inputTokens;
        private long outputTokens;
        private long retrievalMs;
        private long generationMs;
        private int retrievedCount;
        private int citedCount;
        private Double topSimilarity;
        private String chatModel;

        private Attempt(long userId, int questionChars, AssistantScope scope, String promptVersion) {
            this.userId = userId;
            this.questionChars = questionChars;
            this.scope = scope;
            this.promptVersion = promptVersion;
        }

        private long elapsedMs() {
            return (System.nanoTime() - startedNanos) / 1_000_000;
        }
    }
}
