package com.chaekdojang.api.domain.assistant;

import com.chaekdojang.api.domain.assistant.ReviewIndexStore.IndexCandidate;
import com.chaekdojang.api.domain.review.ai.ReviewAiSummaryProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 원본 독후감과 색인을 맞춘다(reconcile). 독후감 저장·수정·삭제 코드에 끼어들지 않고,
 * 한 번 돌 때마다 ① 지워진 것 정리 ② 새로 생기거나 바뀐 것 색인을 한다.
 *
 * <p>여러 독후감의 청크를 모아 임베딩을 한 번에 요청하고(API 호출 수 최소화), 저장은 독후감마다
 * 트랜잭션을 따로 둔다. 외부 호출은 트랜잭션 밖에서 해서 DB 연결을 오래 잡지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewIndexer {

    private final ReviewIndexStore store;
    private final ReviewChunker chunker;
    private final OpenAiEmbeddingClient embeddingClient;
    private final ReadingAssistantProperties properties;
    private final ReviewAiSummaryProperties openAi;
    private final TransactionTemplate transactionTemplate;

    public record RunResult(int removed, int indexed, int failed) {}

    public RunResult runOnce() {
        if (!properties.isEnabled() || openAi.getApiKey() == null || openAi.getApiKey().isBlank()) {
            return new RunResult(0, 0, 0);
        }
        boolean global = properties.isGlobalEnabled();
        int removed = store.deleteOrphans(global);
        String model = properties.getEmbeddingModel();
        int chunkMaxChars = properties.getChunkMaxChars();
        List<IndexCandidate> candidates = store.findStale(
                global, model, chunkMaxChars, properties.getMaxIndexFailures(),
                LocalDateTime.now().minus(properties.getIndexRetryDelay()),
                Math.max(1, properties.getIndexBatchSize()));
        if (candidates.isEmpty()) return new RunResult(removed, 0, 0);

        List<List<String>> chunksPerReview = new ArrayList<>();
        List<String> embeddingInputs = new ArrayList<>();
        for (IndexCandidate candidate : candidates) {
            List<String> chunks = chunker.chunk(candidate.content());
            chunksPerReview.add(chunks);
            for (String chunk : chunks) {
                embeddingInputs.add(embeddingInput(candidate.bookTitle(), candidate.bookAuthor(), chunk));
            }
        }

        EmbeddingResult embeddings;
        try {
            embeddings = embeddingClient.embed(embeddingInputs);
        } catch (AiCallException e) {
            log.warn("reading-assistant index failed: reviews={} reason={}", candidates.size(), e.getReason());
            for (IndexCandidate candidate : candidates) {
                transactionTemplate.executeWithoutResult(status ->
                        store.markFailed(candidate, model, chunkMaxChars, e.getReason().name()));
            }
            return new RunResult(removed, 0, candidates.size());
        }

        int offset = 0;
        int indexed = 0;
        for (int i = 0; i < candidates.size(); i++) {
            IndexCandidate candidate = candidates.get(i);
            List<String> chunks = chunksPerReview.get(i);
            List<float[]> vectors = embeddings.vectors().subList(offset, offset + chunks.size());
            offset += chunks.size();
            Boolean saved = transactionTemplate.execute(status -> {
                if (!store.lockAndCheckIndexable(candidate.reviewId(), candidate.userId(), global)) return false;
                store.replaceChunks(candidate, model, chunkMaxChars, chunks, vectors);
                return true;
            });
            if (Boolean.TRUE.equals(saved)) indexed++;
        }
        log.info("reading-assistant index: reviews={} chunks={} embeddingTokens={} latencyMs={} removed={}",
                indexed, embeddingInputs.size(), embeddings.inputTokens(), embeddings.latencyMs(), removed);
        return new RunResult(removed, indexed, 0);
    }

    /** 임베딩 입력 앞에 책 정보를 붙여 "그 책 어땠지?" 같은 질문도 찾게 한다. 저장하는 청크 본문에는 붙이지 않는다. */
    static String embeddingInput(String bookTitle, String bookAuthor, String chunk) {
        if (bookTitle == null || bookTitle.isBlank()) return chunk;
        String book = bookAuthor == null || bookAuthor.isBlank() ? bookTitle : bookTitle + " / " + bookAuthor;
        return "책: " + book + "\n" + chunk;
    }
}
