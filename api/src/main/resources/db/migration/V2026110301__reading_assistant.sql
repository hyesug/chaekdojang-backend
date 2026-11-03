-- AI 독서 도우미(내 독후감 RAG).
-- vector 확장은 슈퍼유저 전용이다. 운영·스테이징 RDS 에서는 배포 전에 관리자 계정으로
-- `CREATE EXTENSION vector;` 를 먼저 실행해 둔다(이미 있으면 아래 줄은 건너뛴다).
-- 절차: docs/ai/reading-assistant-operations.md
CREATE EXTENSION IF NOT EXISTS vector;

-- 도우미를 켠 사용자. 행이 있으면 켜짐 — 이 사용자의 독후감만 색인한다.
CREATE TABLE reading_assistant_users (
    user_id BIGINT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    enabled_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 독후감별 색인 상태. source_hash·embedding_model·chunk_max_chars 중 하나라도 지금과 다르면 다시 색인한다.
CREATE TABLE review_index_states (
    review_id BIGINT PRIMARY KEY REFERENCES reviews(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    source_hash VARCHAR(64) NOT NULL,
    embedding_model VARCHAR(100) NOT NULL,
    chunk_max_chars INTEGER NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('INDEXED', 'FAILED')),
    chunk_count INTEGER NOT NULL DEFAULT 0,
    failure_count INTEGER NOT NULL DEFAULT 0,
    last_error VARCHAR(300),
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_review_index_states_user ON review_index_states(user_id);

-- 검색 단위. 검색은 늘 한 사용자 안에서만 하므로 user_id 인덱스 + 정확 검색으로 시작한다(근사 인덱스는 측정 후).
CREATE TABLE review_chunks (
    id BIGSERIAL PRIMARY KEY,
    review_id BIGINT NOT NULL REFERENCES reviews(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    chunk_index INTEGER NOT NULL,
    content TEXT NOT NULL,
    embedding vector(1536) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_review_chunks_review_index UNIQUE (review_id, chunk_index)
);
CREATE INDEX idx_review_chunks_user ON review_chunks(user_id);

-- 질문 한 번의 처리 기록. 질문 원문과 답변은 저장하지 않는다(길이·토큰·비용·지연만).
CREATE TABLE reading_assistant_queries (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    status VARCHAR(30) NOT NULL,
    question_chars INTEGER NOT NULL,
    retrieved_count INTEGER NOT NULL DEFAULT 0,
    cited_count INTEGER NOT NULL DEFAULT 0,
    top_similarity DOUBLE PRECISION,
    embedding_model VARCHAR(100),
    chat_model VARCHAR(100),
    prompt_version VARCHAR(40),
    embedding_tokens INTEGER NOT NULL DEFAULT 0,
    input_tokens INTEGER NOT NULL DEFAULT 0,
    output_tokens INTEGER NOT NULL DEFAULT 0,
    estimated_cost NUMERIC(18, 8) NOT NULL DEFAULT 0,
    retrieval_ms BIGINT NOT NULL DEFAULT 0,
    generation_ms BIGINT NOT NULL DEFAULT 0,
    total_ms BIGINT NOT NULL DEFAULT 0,
    error_type VARCHAR(40),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_reading_assistant_queries_user_created ON reading_assistant_queries(user_id, created_at DESC);
CREATE INDEX idx_reading_assistant_queries_created ON reading_assistant_queries(created_at DESC);
