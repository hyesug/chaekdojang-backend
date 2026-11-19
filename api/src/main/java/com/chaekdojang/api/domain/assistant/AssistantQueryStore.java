package com.chaekdojang.api.domain.assistant;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Collection;

/** 질문 처리 기록(reading_assistant_queries). 질문 원문·답변은 받지도 저장하지도 않는다. */
@Repository
@RequiredArgsConstructor
public class AssistantQueryStore {

    private final NamedParameterJdbcTemplate jdbc;

    public record QueryRecord(
            long userId, AssistantAnswerStatus status, int questionChars,
            int retrievedCount, int citedCount, Double topSimilarity,
            String embeddingModel, String chatModel, String promptVersion,
            long embeddingTokens, long inputTokens, long outputTokens, BigDecimal estimatedCost,
            long retrievalMs, long generationMs, long totalMs, String errorType, AssistantScope scope) {}

    public void insert(QueryRecord record) {
        jdbc.update("""
                INSERT INTO reading_assistant_queries
                    (user_id, status, question_chars, retrieved_count, cited_count, top_similarity,
                     embedding_model, chat_model, prompt_version, embedding_tokens, input_tokens, output_tokens,
                     estimated_cost, retrieval_ms, generation_ms, total_ms, error_type, scope, created_at)
                VALUES (:userId, :status, :questionChars, :retrievedCount, :citedCount, :topSimilarity,
                        :embeddingModel, :chatModel, :promptVersion, :embeddingTokens, :inputTokens, :outputTokens,
                        :estimatedCost, :retrievalMs, :generationMs, :totalMs, :errorType, :scope, :createdAt)
                """, new MapSqlParameterSource()
                .addValue("userId", record.userId())
                .addValue("status", record.status().name())
                .addValue("questionChars", record.questionChars())
                .addValue("retrievedCount", record.retrievedCount())
                .addValue("citedCount", record.citedCount())
                .addValue("topSimilarity", record.topSimilarity())
                .addValue("embeddingModel", record.embeddingModel())
                .addValue("chatModel", record.chatModel())
                .addValue("promptVersion", record.promptVersion())
                .addValue("embeddingTokens", record.embeddingTokens())
                .addValue("inputTokens", record.inputTokens())
                .addValue("outputTokens", record.outputTokens())
                .addValue("estimatedCost", record.estimatedCost())
                .addValue("retrievalMs", record.retrievalMs())
                .addValue("generationMs", record.generationMs())
                .addValue("totalMs", record.totalMs())
                .addValue("errorType", record.errorType())
                .addValue("scope", record.scope().name())
                .addValue("createdAt", Timestamp.valueOf(LocalDateTime.now())));
    }

    public int countSince(long userId, Collection<AssistantAnswerStatus> statuses, LocalDateTime since) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM reading_assistant_queries
                WHERE user_id = :userId AND status IN (:statuses) AND created_at >= :since
                """, new MapSqlParameterSource()
                .addValue("userId", userId)
                .addValue("statuses", statuses.stream().map(Enum::name).toList())
                .addValue("since", Timestamp.valueOf(since)), Integer.class);
        return count == null ? 0 : count;
    }
}
