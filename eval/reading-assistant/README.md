# AI 독서 도우미 평가

합성 독후감(실제 사용자 글 아님)과 질문 세트로 검색·답변 품질을 재고, 설정을 바꾸기 전후를 비교한다.

- 평가 세트: `api/src/test/resources/eval/reading-assistant-eval.json` — 사용자 2명, 독후감 18편, 질문 30개
  - `single` 한 편이 정답 / `multi` 여러 편 / `none` 내 독후감에 없는 내용 / `leak` 다른 사용자만 쓴 내용
- 실행기: `ReadingAssistantEvalRunner` — pgvector 컨테이너에 마이그레이션을 적용하고 **실제 OpenAI** 로 색인·검색·답변
- 리포트: `report.py` — 지표 계산, 기준 유사도 조정표, 두 결과 비교 (Python 3.10+, 표준 라이브러리만)

## 실행

Docker 가 켜져 있어야 한다. 비용은 질문 30개 기준 답변 모델 단가에 따라 수 센트 수준이다.

PowerShell:

```powershell
cd api
$env:READING_ASSISTANT_EVAL = "true"
$env:OPENAI_API_KEY = "<키>"
$env:READING_ASSISTANT_EVAL_LABEL = "baseline"
# 비용을 기록하려면 답변 모델 단가(USD/100만 토큰)도 넣는다
$env:READING_ASSISTANT_CHAT_INPUT_COST_PER_MILLION_TOKENS = "<입력 단가>"
$env:READING_ASSISTANT_CHAT_OUTPUT_COST_PER_MILLION_TOKENS = "<출력 단가>"
./gradlew test --tests "*ReadingAssistantEvalRunner" --no-daemon
cd ..
python eval/reading-assistant/report.py (Get-ChildItem api/build/eval/*.json | Sort-Object LastWriteTime | Select-Object -Last 1).FullName
```

설정을 바꿔 다시 돌린 뒤 두 결과를 비교한다(예: 기준 유사도 0.3):

```powershell
$env:READING_ASSISTANT_MIN_SIMILARITY = "0.3"; $env:READING_ASSISTANT_EVAL_LABEL = "sim030"
./gradlew test --tests "*ReadingAssistantEvalRunner" --no-daemon
python eval/reading-assistant/report.py api/build/eval/reading-assistant-baseline-....json api/build/eval/reading-assistant-sim030-....json --out docs/ai/eval-results.md
```

## 지표

| 지표 | 뜻 |
|---|---|
| Recall@k | 정답 독후감 중 검색 상위 k 개 안에 든 비율 (single·multi) |
| MRR | 첫 정답 독후감 순위의 역수 평균 — 1 이면 늘 1등 |
| 답변 비율 / 근거 인용 | 답할 수 있는 질문에 답했는지, 그 근거로 정답 독후감을 인용했는지 |
| 인용 정확도 | 인용한 독후감 중 정답의 비율 |
| 답하지 않음 | none·leak 질문에 답을 지어내지 않은 비율 |
| LLM 호출 생략 | none·leak 질문에서 기준 유사도로 답변 모델 호출을 막은 비율(비용 절약) |
| 기준 유사도 조정표 | 기준값별로 "답할 질문을 놓치는 정도"와 "LLM 호출을 막는 정도"의 균형 — `READING_ASSISTANT_MIN_SIMILARITY` 선택 근거 |

다른 사용자의 독후감이 검색되면 실행기가 바로 실패한다 — 격리는 점수가 아니라 지켜야 할 조건이다.
LLM 이 쓴 답의 사실성은 인용 검증으로 일부만 잡히므로, 바뀐 버전은 "살펴볼 질문" 목록과 답변 몇 개를 직접 읽어 확인한다.
