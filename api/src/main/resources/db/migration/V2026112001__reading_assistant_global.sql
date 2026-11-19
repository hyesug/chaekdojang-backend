-- AI 독서 도우미 전체 검색: 책도장의 공개 독후감 전체를 검색 대상으로 넓힌다.
-- 설계: docs/ai/reading-assistant-global.md

-- 작성자가 내 공개 독후감을 다른 사람의 AI 검색에서 뺄 수 있게 한다(기본: 포함)
ALTER TABLE users ADD COLUMN ai_search_opt_out BOOLEAN NOT NULL DEFAULT false;

-- 전체 검색 질문 전송 안내를 확인한 시각(한 번만 묻는다)
ALTER TABLE users ADD COLUMN ai_assistant_notice_at TIMESTAMP;

-- 질문 기록에 검색 범위를 남겨 범위별 품질·비용을 비교한다
ALTER TABLE reading_assistant_queries ADD COLUMN scope VARCHAR(10) NOT NULL DEFAULT 'MINE';
