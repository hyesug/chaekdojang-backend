package com.chaekdojang.api.domain.assistant;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 색인 상태·청크·벡터 검색을 다루는 저장소. pgvector 의 vector 타입은 JPA 엔티티로 두지 않고
 * SQL 로 직접 다룬다(테스트용 H2 가 vector 타입을 모르기 때문). PostgreSQL 전용 SQL 이다.
 *
 * <p>"색인할 대상"은 탈퇴하지 않은 사용자의 삭제되지 않은 독후감 중
 * ① 도우미(내 독후감 검색)를 켠 사용자의 글 전부, ② 전체 검색이 켜져 있으면 공개·비스포일러이고
 * 작성자가 AI 검색 제외를 하지 않은 글이다. 같은 글은 한 번만 색인하고, 어느 검색에 보일지는 질문 때 조건으로 거른다.
 * 독후감 저장 코드에 연결하지 않고, 원본과 색인을 주기적으로 비교(source_hash)해서 맞춘다.
 */
@Repository
@RequiredArgsConstructor
public class ReviewIndexStore {

    /** 책 제목·저자·본문 중 하나라도 바뀌면 달라지는 값. 임베딩 입력에 책 정보가 들어가므로 함께 넣는다. */
    private static final String SOURCE_HASH =
            "md5(concat_ws(E'\\n', coalesce(b.title, ''), coalesce(b.author, ''), r.content))";

    private static final String INDEXABLE_FROM = """
            reviews r
            JOIN users u ON u.id = r.author_id AND u.deleted_at IS NULL
            LEFT JOIN books b ON b.id = r.book_id
            """;

    /** 전체 검색에 보여도 되는 글(질문 때도 같은 조건으로 다시 거른다). */
    private static final String PUBLIC_REVIEW =
            "r.hidden = false AND r.spoiler = false AND u.ai_search_opt_out = false";

    /** 색인 대상 조건. :global 이 false 면 ② 는 빠진다. */
    private static final String INDEXABLE_WHERE = """
            r.deleted_at IS NULL
            AND (EXISTS (SELECT 1 FROM reading_assistant_users au WHERE au.user_id = r.author_id)
                 OR (:global AND %s))
            """.formatted(PUBLIC_REVIEW);

    private final NamedParameterJdbcTemplate jdbc;

    public record IndexCandidate(
            long reviewId, long userId, String bookTitle, String bookAuthor, String content, String sourceHash) {}

    public record ChunkHit(
            long reviewId, int chunkIndex, String content, String bookTitle, String bookAuthor,
            int rating, LocalDateTime writtenAt, double similarity, long authorId, String authorNickname) {}

    public record IndexCounts(long totalReviews, long indexedReviews, long failedReviews) {
        public long pendingReviews() { return Math.max(0, totalReviews - indexedReviews - failedReviews); }
    }

    /** 처음 보거나, 원문·모델·청크 기준이 바뀌었거나, 재시도할 때가 된 실패 건. */
    public List<IndexCandidate> findStale(
            boolean global, String model, int chunkMaxChars, int maxFailures, LocalDateTime retryBefore, int limit) {
        String sql = """
                SELECT r.id AS review_id, r.author_id AS user_id, b.title AS book_title, b.author AS book_author,
                       r.content AS content, %1$s AS source_hash
                FROM %2$s
                LEFT JOIN review_index_states s ON s.review_id = r.id
                WHERE %3$s
                  AND (s.review_id IS NULL
                       OR s.source_hash <> %1$s
                       OR s.embedding_model <> :model
                       OR s.chunk_max_chars <> :chunkMaxChars
                       OR (s.status = 'FAILED' AND s.failure_count < :maxFailures AND s.updated_at < :retryBefore))
                ORDER BY r.id
                LIMIT :limit
                """.formatted(SOURCE_HASH, INDEXABLE_FROM, INDEXABLE_WHERE);
        return jdbc.query(sql, new MapSqlParameterSource()
                        .addValue("global", global)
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
     * 작성자 행과 도우미 설정 행을 잠근 뒤, 이 글이 아직 색인 대상인지 다시 본다.
     * 도우미 끄기·AI 검색 제외 요청과 색인 저장이 엇갈리지 않게 한다 — 그쪽이 먼저 끝났으면 false 라 저장하지 않는다.
     * 잠금 순서(users → reading_assistant_users)를 지킨다. 트랜잭션 안에서 불러야 한다.
     */
    public boolean lockAndCheckIndexable(long reviewId, long userId, boolean global) {
        Map<String, Long> user = Map.of("userId", userId);
        jdbc.queryForList("SELECT id FROM users WHERE id = :userId FOR UPDATE", user, Long.class);
        jdbc.queryForList("SELECT user_id FROM reading_assistant_users WHERE user_id = :userId FOR UPDATE",
                user, Long.class);
        Boolean indexable = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM " + INDEXABLE_FROM + " WHERE r.id = :reviewId AND " + INDEXABLE_WHERE + ")",
                new MapSqlParameterSource().addValue("reviewId", reviewId).addValue("global", global), Boolean.class);
        return Boolean.TRUE.equals(indexable);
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

    /** 탈퇴한 사용자의 설정과, 더는 색인 대상이 아닌 글(지워짐·끔·비공개 전환·제외 설정)의 청크와 상태를 정리한다. */
    public int deleteOrphans(boolean global) {
        int removed = jdbc.update("""
                DELETE FROM reading_assistant_users au
                WHERE EXISTS (SELECT 1 FROM users u WHERE u.id = au.user_id AND u.deleted_at IS NOT NULL)
                """, Map.of());
        return removed + deleteNotIndexable(null, global);
    }

    /** userId 가 있으면 그 사용자의 글만, 없으면 전체에서 색인 대상이 아닌 청크·상태를 지운다. */
    private int deleteNotIndexable(Long userId, boolean global) {
        String stillIndexable = "SELECT 1 FROM " + INDEXABLE_FROM + " WHERE r.id = %s AND " + INDEXABLE_WHERE;
        String chunkFilter = userId == null ? "" : " AND c.user_id = :userId";
        String stateFilter = userId == null ? "" : " AND s.user_id = :userId";
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("global", global).addValue("userId", userId);
        int removed = jdbc.update("DELETE FROM review_chunks c WHERE NOT EXISTS ("
                + stillIndexable.formatted("c.review_id") + ")" + chunkFilter, params);
        removed += jdbc.update("DELETE FROM review_index_states s WHERE NOT EXISTS ("
                + stillIndexable.formatted("s.review_id") + ")" + stateFilter, params);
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
     * 도우미(내 독후감 검색) 끄기 — 설정 행을 먼저 지워(색인 저장 쪽 잠금과 순서를 맞춤), 그 사용자의 글 중
     * 전체 검색 대상이 아닌 글(나만 보기·스포일러, 전체 검색이 꺼져 있으면 전부)의 청크·상태를 바로 지운다.
     * 트랜잭션 안에서 불러야 한다.
     */
    public void deactivate(long userId, boolean global) {
        jdbc.update("DELETE FROM reading_assistant_users WHERE user_id = :userId", Map.of("userId", userId));
        deleteNotIndexable(userId, global);
    }

    public boolean isAiSearchOptOut(long userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT ai_search_opt_out FROM users WHERE id = :userId", Map.of("userId", userId), Boolean.class));
    }

    /**
     * 내 공개 독후감을 다른 사람의 AI 검색에서 빼거나 넣는다. 빼면 내 독후감 검색에 필요 없는 사본을 바로 지운다.
     * 질문 때도 같은 조건으로 거르므로 지우기 전이라도 다른 사람 검색에는 나오지 않는다. 트랜잭션 안에서 불러야 한다.
     */
    public void setAiSearchOptOut(long userId, boolean optOut, boolean global) {
        jdbc.update("UPDATE users SET ai_search_opt_out = :optOut WHERE id = :userId",
                new MapSqlParameterSource().addValue("optOut", optOut).addValue("userId", userId));
        if (optOut) deleteNotIndexable(userId, global);
    }

    public boolean isNoticeAcknowledged(long userId) {
        return !jdbc.queryForList("SELECT id FROM users WHERE id = :userId AND ai_assistant_notice_at IS NOT NULL",
                Map.of("userId", userId), Long.class).isEmpty();
    }

    public void acknowledgeNotice(long userId) {
        jdbc.update("""
                UPDATE users SET ai_assistant_notice_at = CURRENT_TIMESTAMP
                WHERE id = :userId AND ai_assistant_notice_at IS NULL
                """, Map.of("userId", userId));
    }

    /** 전체 검색에서 찾을 수 있는(색인이 끝난 공개) 독후감 수. */
    public long countGlobalIndexed(String model) {
        Long count = jdbc.queryForObject("""
                SELECT count(*)
                FROM review_index_states s
                JOIN reviews r ON r.id = s.review_id AND r.deleted_at IS NULL
                JOIN users u ON u.id = r.author_id AND u.deleted_at IS NULL
                WHERE s.status = 'INDEXED' AND s.embedding_model = :model AND %s
                """.formatted(PUBLIC_REVIEW), Map.of("model", model), Long.class);
        return count == null ? 0 : count;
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
                               r.rating, r.created_at, r.author_id, u.nickname,
                               1 - (c.embedding <=> CAST(:query AS vector)) AS similarity
                        FROM review_chunks c
                        JOIN reviews r ON r.id = c.review_id
                        JOIN users u ON u.id = r.author_id
                        LEFT JOIN books b ON b.id = r.book_id
                        WHERE c.user_id = :userId AND r.author_id = :userId AND r.deleted_at IS NULL
                        ORDER BY c.embedding <=> CAST(:query AS vector)
                        LIMIT :limit
                        """,
                new MapSqlParameterSource()
                        .addValue("userId", userId)
                        .addValue("query", toVectorLiteral(query))
                        .addValue("limit", limit),
                ReviewIndexStore::chunkHit);
    }

    /**
     * 공개 독후감 전체에서 질문 벡터와 가까운 청크를 찾는다. 색인에 남아 있어도 지금 공개가 아니면
     * (삭제·나만 보기·스포일러·작성자 탈퇴·AI 검색 제외 중 하나라도) 나오지 않는다.
     */
    public List<ChunkHit> searchPublic(float[] query, int limit) {
        return jdbc.query("""
                        SELECT c.review_id, c.chunk_index, c.content, b.title AS book_title, b.author AS book_author,
                               r.rating, r.created_at, r.author_id, u.nickname,
                               1 - (c.embedding <=> CAST(:query AS vector)) AS similarity
                        FROM review_chunks c
                        JOIN reviews r ON r.id = c.review_id AND r.deleted_at IS NULL
                        JOIN users u ON u.id = r.author_id AND u.deleted_at IS NULL
                        LEFT JOIN books b ON b.id = r.book_id
                        WHERE c.user_id = r.author_id AND %s
                        ORDER BY c.embedding <=> CAST(:query AS vector)
                        LIMIT :limit
                        """.formatted(PUBLIC_REVIEW),
                new MapSqlParameterSource()
                        .addValue("query", toVectorLiteral(query))
                        .addValue("limit", limit),
                ReviewIndexStore::chunkHit);
    }

    private static ChunkHit chunkHit(ResultSet rs, int rowNum) throws SQLException {
        return new ChunkHit(
                rs.getLong("review_id"), rs.getInt("chunk_index"), rs.getString("content"),
                rs.getString("book_title"), rs.getString("book_author"), rs.getInt("rating"),
                rs.getTimestamp("created_at").toLocalDateTime(), rs.getDouble("similarity"),
                rs.getLong("author_id"), rs.getString("nickname"));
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
