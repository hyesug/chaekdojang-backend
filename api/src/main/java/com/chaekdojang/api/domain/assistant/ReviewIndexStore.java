package com.chaekdojang.api.domain.assistant;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 색인 상태·청크·벡터 검색을 다루는 저장소. pgvector 의 vector 타입은 JPA 엔티티로 두지 않고
 * SQL 로 직접 다룬다(테스트용 H2 가 vector 타입을 모르기 때문). PostgreSQL 전용 SQL 이다.
 *
 * <p>"색인할 대상"은 도우미를 켠, 탈퇴하지 않은 사용자의 삭제되지 않은 독후감이다.
 * 독후감 저장 코드에 연결하지 않고, 원본과 색인을 주기적으로 비교(source_hash)해서 맞춘다.
 */
@Repository
@RequiredArgsConstructor
public class ReviewIndexStore {

    /** 책 제목·저자·본문 중 하나라도 바뀌면 달라지는 값. 임베딩 입력에 책 정보가 들어가므로 함께 넣는다. */
    private static final String SOURCE_HASH =
            "md5(concat_ws(E'\\n', coalesce(b.title, ''), coalesce(b.author, ''), r.content))";

    private static final String INDEXABLE_REVIEW = """
            reviews r
            JOIN reading_assistant_users au ON au.user_id = r.author_id
            JOIN users u ON u.id = r.author_id AND u.deleted_at IS NULL
            LEFT JOIN books b ON b.id = r.book_id
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public record IndexCandidate(
            long reviewId, long userId, String bookTitle, String bookAuthor, String content, String sourceHash) {}

    public record ChunkHit(
            long reviewId, int chunkIndex, String content, String bookTitle, String bookAuthor,
            int rating, LocalDateTime writtenAt, double similarity) {}

    public record IndexCounts(long totalReviews, long indexedReviews, long failedReviews) {
        public long pendingReviews() { return Math.max(0, totalReviews - indexedReviews - failedReviews); }
    }

    /** 처음 보거나, 원문·모델·청크 기준이 바뀌었거나, 재시도할 때가 된 실패 건. */
    public List<IndexCandidate> findStale(
            String model, int chunkMaxChars, int maxFailures, LocalDateTime retryBefore, int limit) {
        String sql = """
                SELECT r.id AS review_id, r.author_id AS user_id, b.title AS book_title, b.author AS book_author,
                       r.content AS content, %1$s AS source_hash
                FROM %2$s
                LEFT JOIN review_index_states s ON s.review_id = r.id
                WHERE r.deleted_at IS NULL
                  AND (s.review_id IS NULL
                       OR s.source_hash <> %1$s
                       OR s.embedding_model <> :model
                       OR s.chunk_max_chars <> :chunkMaxChars
                       OR (s.status = 'FAILED' AND s.failure_count < :maxFailures AND s.updated_at < :retryBefore))
                ORDER BY r.id
                LIMIT :limit
                """.formatted(SOURCE_HASH, INDEXABLE_REVIEW);
        return jdbc.query(sql, new MapSqlParameterSource()
                        .addValue("model", model)
                        .addValue("chunkMaxChars", chunkMaxChars)
                        .addValue("maxFailures", maxFailures)
                        .addValue("retryBefore", Timestamp.valueOf(retryBefore))
                        .addValue("limit", limit),
                (rs, i) -> new IndexCandidate(
                        rs.getLong("review_id"), rs.getLong("user_id"),
                        rs.getString("book_title"), rs.getString("book_author"),
                        rs.getString("content"), rs.getString("source_hash")));
    }

    /**
     * 사용자 행을 잠가서, 도우미를 끄는 요청과 색인 저장이 엇갈리지 않게 한다.
     * 끄기가 먼저 끝났으면 false — 저장하지 않는다. 트랜잭션 안에서 불러야 한다.
     */
    public boolean lockEnabledUser(long userId) {
        return !jdbc.queryForList(
                "SELECT user_id FROM reading_assistant_users WHERE user_id = :userId FOR UPDATE",
                Map.of("userId", userId), Long.class).isEmpty();
    }

    /** 독후감 한 편의 청크를 통째로 바꾸고 상태를 INDEXED 로. 트랜잭션 안에서 불러야 한다. */
    public void replaceChunks(IndexCandidate review, String model, int chunkMaxChars,
                              List<String> chunks, List<float[]> embeddings) {
        if (chunks.size() != embeddings.size()) {
            throw new IllegalArgumentException("chunks and embeddings must have the same size.");
        }
        jdbc.update("DELETE FROM review_chunks WHERE review_id = :reviewId", Map.of("reviewId", review.reviewId()));
        MapSqlParameterSource[] rows = new MapSqlParameterSource[chunks.size()];
        for (int i = 0; i < chunks.size(); i++) {
            rows[i] = new MapSqlParameterSource()
                    .addValue("reviewId", review.reviewId())
                    .addValue("userId", review.userId())
                    .addValue("chunkIndex", i)
                    .addValue("content", chunks.get(i))
                    .addValue("embedding", toVectorLiteral(embeddings.get(i)));
        }
        if (rows.length > 0) {
            jdbc.batchUpdate("""
                    INSERT INTO review_chunks (review_id, user_id, chunk_index, content, embedding)
                    VALUES (:reviewId, :userId, :chunkIndex, :content, CAST(:embedding AS vector))
                    """, rows);
        }
        jdbc.update("""
                INSERT INTO review_index_states
                    (review_id, user_id, source_hash, embedding_model, chunk_max_chars, status, chunk_count,
                     failure_count, last_error, updated_at)
                VALUES (:reviewId, :userId, :sourceHash, :model, :chunkMaxChars, 'INDEXED', :chunkCount,
                        0, NULL, CURRENT_TIMESTAMP)
                ON CONFLICT (review_id) DO UPDATE SET
                    user_id = EXCLUDED.user_id,
                    source_hash = EXCLUDED.source_hash,
                    embedding_model = EXCLUDED.embedding_model,
                    chunk_max_chars = EXCLUDED.chunk_max_chars,
                    status = 'INDEXED',
                    chunk_count = EXCLUDED.chunk_count,
                    failure_count = 0,
                    last_error = NULL,
                    updated_at = CURRENT_TIMESTAMP
                """, stateParams(review, model, chunkMaxChars).addValue("chunkCount", chunks.size()));
    }

    /**
     * 색인 실패. 같은 원문으로 연달아 실패한 횟수를 센다(원문이 바뀌면 1부터).
     * 수정 전 내용이 검색되지 않도록 기존 청크는 지운다. 트랜잭션 안에서 불러야 한다.
     */
    public void markFailed(IndexCandidate review, String model, int chunkMaxChars, String error) {
        jdbc.update("DELETE FROM review_chunks WHERE review_id = :reviewId", Map.of("reviewId", review.reviewId()));
        jdbc.update("""
                INSERT INTO review_index_states
                    (review_id, user_id, source_hash, embedding_model, chunk_max_chars, status, chunk_count,
                     failure_count, last_error, updated_at)
                VALUES (:reviewId, :userId, :sourceHash, :model, :chunkMaxChars, 'FAILED', 0,
                        1, :error, CURRENT_TIMESTAMP)
                ON CONFLICT (review_id) DO UPDATE SET
                    failure_count = CASE
                        WHEN review_index_states.status = 'FAILED'
                             AND review_index_states.source_hash = EXCLUDED.source_hash
                        THEN review_index_states.failure_count + 1
                        ELSE 1 END,
                    user_id = EXCLUDED.user_id,
                    source_hash = EXCLUDED.source_hash,
                    embedding_model = EXCLUDED.embedding_model,
                    chunk_max_chars = EXCLUDED.chunk_max_chars,
                    status = 'FAILED',
                    chunk_count = 0,
                    last_error = EXCLUDED.last_error,
                    updated_at = CURRENT_TIMESTAMP
                """, stateParams(review, model, chunkMaxChars).addValue("error", truncate(error, 300)));
    }

    /** 탈퇴한 사용자의 설정, 지워진 독후감·끈 사용자의 청크와 상태를 정리한다. */
    public int deleteOrphans() {
        int removed = jdbc.update("""
                DELETE FROM reading_assistant_users au
                WHERE EXISTS (SELECT 1 FROM users u WHERE u.id = au.user_id AND u.deleted_at IS NOT NULL)
                """, Map.of());
        String stillIndexable = """
                SELECT 1 FROM %s
                WHERE r.id = %s AND r.deleted_at IS NULL
                """;
        removed += jdbc.update("DELETE FROM review_chunks c WHERE NOT EXISTS ("
                + stillIndexable.formatted(INDEXABLE_REVIEW, "c.review_id") + ")", Map.of());
        removed += jdbc.update("DELETE FROM review_index_states s WHERE NOT EXISTS ("
                + stillIndexable.formatted(INDEXABLE_REVIEW, "s.review_id") + ")", Map.of());
        return removed;
    }

    public boolean isActivated(long userId) {
        return !jdbc.queryForList("SELECT user_id FROM reading_assistant_users WHERE user_id = :userId",
                Map.of("userId", userId), Long.class).isEmpty();
    }

    /** 도우미 켜기(이미 켜져 있으면 그대로). 색인은 스케줄러가 이어서 한다. */
    public void activate(long userId) {
        jdbc.update("""
                INSERT INTO reading_assistant_users (user_id, enabled_at) VALUES (:userId, CURRENT_TIMESTAMP)
                ON CONFLICT (user_id) DO NOTHING
                """, Map.of("userId", userId));
    }

    /**
     * 도우미 끄기 — 설정 행을 먼저 지워(색인 저장 쪽 잠금과 순서를 맞춤) 그 사용자의 청크·상태를 바로 지운다.
     * 트랜잭션 안에서 불러야 한다.
     */
    public void deactivate(long userId) {
        Map<String, Long> params = Map.of("userId", userId);
        jdbc.update("DELETE FROM reading_assistant_users WHERE user_id = :userId", params);
        jdbc.update("DELETE FROM review_chunks WHERE user_id = :userId", params);
        jdbc.update("DELETE FROM review_index_states WHERE user_id = :userId", params);
    }

    public IndexCounts countsForUser(long userId, String model, int chunkMaxChars, int maxFailures) {
        String sql = """
                SELECT count(*) AS total,
                       count(*) FILTER (WHERE s.status = 'INDEXED' AND s.source_hash = %1$s
                                        AND s.embedding_model = :model AND s.chunk_max_chars = :chunkMaxChars) AS indexed,
                       count(*) FILTER (WHERE s.status = 'FAILED' AND s.source_hash = %1$s
                                        AND s.failure_count >= :maxFailures) AS failed
                FROM reviews r
                LEFT JOIN books b ON b.id = r.book_id
                LEFT JOIN review_index_states s ON s.review_id = r.id
                WHERE r.author_id = :userId AND r.deleted_at IS NULL
                """.formatted(SOURCE_HASH);
        return jdbc.queryForObject(sql, new MapSqlParameterSource()
                        .addValue("userId", userId)
                        .addValue("model", model)
                        .addValue("chunkMaxChars", chunkMaxChars)
                        .addValue("maxFailures", maxFailures),
                (rs, i) -> new IndexCounts(rs.getLong("total"), rs.getLong("indexed"), rs.getLong("failed")));
    }

    /**
     * 질문 벡터와 가까운 청크를 찾는다. 사용자 조건을 청크(user_id)와 원본 독후감(author_id) 양쪽에 걸어,
     * 청크 쪽 값이 잘못 들어가도 다른 사람의 글이 나오지 않게 한다. 지워진 독후감도 바로 빠진다.
     */
    public List<ChunkHit> search(long userId, float[] query, int limit) {
        return jdbc.query("""
                        SELECT c.review_id, c.chunk_index, c.content, b.title AS book_title, b.author AS book_author,
                               r.rating, r.created_at,
                               1 - (c.embedding <=> CAST(:query AS vector)) AS similarity
                        FROM review_chunks c
                        JOIN reviews r ON r.id = c.review_id
                        LEFT JOIN books b ON b.id = r.book_id
                        WHERE c.user_id = :userId AND r.author_id = :userId AND r.deleted_at IS NULL
                        ORDER BY c.embedding <=> CAST(:query AS vector)
                        LIMIT :limit
                        """,
                new MapSqlParameterSource()
                        .addValue("userId", userId)
                        .addValue("query", toVectorLiteral(query))
                        .addValue("limit", limit),
                (rs, i) -> new ChunkHit(
                        rs.getLong("review_id"), rs.getInt("chunk_index"), rs.getString("content"),
                        rs.getString("book_title"), rs.getString("book_author"), rs.getInt("rating"),
                        rs.getTimestamp("created_at").toLocalDateTime(), rs.getDouble("similarity")));
    }

    static String toVectorLiteral(float[] vector) {
        StringBuilder literal = new StringBuilder(vector.length * 12).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) literal.append(',');
            literal.append(vector[i]);
        }
        return literal.append(']').toString();
    }

    private MapSqlParameterSource stateParams(IndexCandidate review, String model, int chunkMaxChars) {
        return new MapSqlParameterSource()
                .addValue("reviewId", review.reviewId())
                .addValue("userId", review.userId())
                .addValue("sourceHash", review.sourceHash())
                .addValue("model", model)
                .addValue("chunkMaxChars", chunkMaxChars);
    }

    private String truncate(String value, int max) {
        if (value == null || value.length() <= max) return value;
        return value.substring(0, max);
    }
}
