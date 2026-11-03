# AI 독서 도우미 — 운영 절차

배포·켜기·점검·되돌리기 순서다. 기능 스위치(`READING_ASSISTANT_ENABLED`)는 기본 꺼짐이라,
코드를 배포해도 켜기 전까지는 외부 AI 호출·색인이 일어나지 않는다.

## 1. 배포 전 (한 번만)

### 1-1. pgvector 확장 설치 — 관리자 계정 필요

`vector` 확장은 슈퍼유저 전용(trusted 아님)이라 앱 계정으로 실행되는 Flyway 가 만들 수 없다.
마이그레이션 `V2026110301__reading_assistant.sql` 이 들어간 버전을 배포하기 **전에**
RDS 관리자(마스터) 계정으로 대상 DB 에 접속해 실행한다. 스테이징 DB 가 따로 있으면 거기에도 한다.

```sql
CREATE EXTENSION IF NOT EXISTS vector;
-- 확인: 버전이 나오면 된다
SELECT extversion FROM pg_extension WHERE extname = 'vector';
```

설치하지 않고 배포하면: 마이그레이션의 `CREATE EXTENSION` 이 권한 오류로 실패한다 → PostgreSQL 은 DDL 도
트랜잭션이라 이 마이그레이션 전체가 취소된다(스키마 변화 없음) → 앱이 뜨지 않아 헬스체크가 실패한다 →
배포 스크립트가 이전 이미지로 자동 롤백한다. 데이터는 안전하지만 배포가 실패하고 잠시 중단이 생긴다.

### 1-2. 개인정보처리방침

도우미를 켜기 전에 웹의 개인정보처리방침 0.3(독후감 AI 기능·OpenAI 국외 이전 항목, AI 독서 도우미 포함)이
운영에 게시돼 있어야 한다.

## 2. 켜기

`.env.production`(스테이징은 `.env.staging`)에 추가하고 앱을 다시 띄운다. 키는 기존 `OPENAI_API_KEY` 를 함께 쓴다.

| 변수 | 기본값 | 설명 |
|---|---|---|
| `READING_ASSISTANT_ENABLED` | `false` | 기능 스위치. `true` 여야 API·색인이 동작 |
| `READING_ASSISTANT_CHAT_MODEL` | 독서카드 모델 | 답변 모델 |
| `READING_ASSISTANT_EMBEDDING_MODEL` | `text-embedding-3-small` | 바꾸면 전체 재색인(자동) |
| `READING_ASSISTANT_DAILY_QUESTION_LIMIT` | `20` | 사용자별 하루 질문 수. 0 이면 무제한 |
| `READING_ASSISTANT_MIN_SIMILARITY` | `0.2` | 이보다 덜 가까우면 답변 모델을 부르지 않음. 평가로 조정 |
| `READING_ASSISTANT_CHAT_INPUT_COST_PER_MILLION_TOKENS` 등 | 독서카드 단가 | 비용 기록용 단가(USD/100만 토큰) |
| `OPENAI_EMBEDDING_COST_PER_MILLION_TOKENS` | `0.02` | 임베딩 단가 |

켠 뒤 사용자는 웹의 `/assistant` 에서 동의하고 도우미를 켠다. 색인은 15초 간격 스케줄러가 맞춘다
(처음 30초 뒤 시작, 한 번에 20편).

## 3. 점검

```sql
-- 색인 상태: 실패가 쌓이는지
SELECT status, count(*), max(updated_at) FROM review_index_states GROUP BY status;
SELECT last_error, count(*) FROM review_index_states WHERE status = 'FAILED' GROUP BY last_error;

-- 최근 7일 질문 결과·비용·지연
SELECT created_at::date AS day, status, count(*),
       round(avg(total_ms)) AS avg_ms,
       percentile_disc(0.95) WITHIN GROUP (ORDER BY total_ms) AS p95_ms,
       sum(estimated_cost) AS cost_usd
FROM reading_assistant_queries
WHERE created_at >= now() - interval '7 days'
GROUP BY 1, 2 ORDER BY 1 DESC, 2;

-- 실패 원인
SELECT error_type, count(*) FROM reading_assistant_queries
WHERE status = 'FAILED' AND created_at >= now() - interval '1 day' GROUP BY 1;
```

앱 로그에서 `reading-assistant index:`(색인 건수·토큰·지연)와 `reading-assistant answer failed`(실패 원인)를 본다.
질문·독후감 본문은 로그와 DB 에 남기지 않는다.

## 4. 끄기·되돌리기

| 상황 | 조치 |
|---|---|
| 비용·품질 문제로 잠시 중단 | `READING_ASSISTANT_ENABLED=false` 후 재시작. API 는 503, 색인 중단. 데이터는 그대로 |
| 코드 문제 | 이전 이미지로 롤백. 마이그레이션은 테이블 추가만 해서 이전 코드와 함께 있어도 문제없다 |
| 데이터 전부 지우기 | 아래 SQL. 사용자 독후감 원본에는 영향 없음 |

```sql
TRUNCATE review_chunks, review_index_states, reading_assistant_users, reading_assistant_queries;
```

사용자가 도우미를 끄면 그 사용자의 청크·색인 상태가 바로 지워지고, 독후감 삭제·탈퇴는 다음 색인 주기(15초)에 정리된다.

## 5. 품질 평가

배포 전후나 설정(모델·기준 유사도·청크 크기)을 바꿀 때 `eval/reading-assistant/README.md` 대로 평가를 돌려 비교한다.
