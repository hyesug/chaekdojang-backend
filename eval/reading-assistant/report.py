"""AI 독서 도우미 평가 리포트.

ReadingAssistantEvalRunner 가 남긴 결과 JSON 을 읽어 검색·답변 지표를 계산하고,
두 파일을 주면 전후를 비교한다. 표준 라이브러리만 쓴다.

    python eval/reading-assistant/report.py api/build/eval/reading-assistant-run-*.json
    python eval/reading-assistant/report.py before.json after.json --out docs/ai/eval-results.md
"""

from __future__ import annotations

import argparse
import json
import statistics
import sys
from pathlib import Path

ANSWERABLE = ("single", "multi")
UNANSWERABLE = ("none", "leak")
REFUSAL_STATUSES = ("NO_ANSWER", "NO_RELEVANT_REVIEWS")
THRESHOLDS = [round(0.10 + 0.05 * i, 2) for i in range(9)]  # 0.10 ~ 0.50


def load(path: str) -> dict:
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def ranked_keys(result: dict) -> list[str]:
    """청크 단위 검색 결과를 독후감 단위 순위로 바꾼다(같은 독후감의 두 번째 청크는 건너뜀)."""
    seen: list[str] = []
    for hit in result["retrieved"]:
        if hit["key"] not in seen:
            seen.append(hit["key"])
    return seen


def recall_at(result: dict, k: int) -> float:
    expected = set(result["expected"])
    return len(expected & set(ranked_keys(result)[:k])) / len(expected)


def reciprocal_rank(result: dict) -> float:
    expected = set(result["expected"])
    for rank, key in enumerate(ranked_keys(result), start=1):
        if key in expected:
            return 1 / rank
    return 0.0


def top_similarity(result: dict) -> float:
    return result["retrieved"][0]["similarity"] if result["retrieved"] else 0.0


def percentile(values: list[float], p: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    index = min(len(ordered) - 1, max(0, round(p / 100 * (len(ordered) - 1))))
    return ordered[index]


def mean(values: list[float]) -> float:
    return statistics.fmean(values) if values else 0.0


def metrics(report: dict) -> dict:
    results = report["results"]
    answerable = [r for r in results if r["type"] in ANSWERABLE]
    unanswerable = [r for r in results if r["type"] in UNANSWERABLE]
    min_similarity = report["config"]["minSimilarity"]

    answered = [r for r in answerable if r.get("status") == "ANSWERED"]
    cited_precision = [
        len(set(r["cited"]) & set(r["expected"])) / len(r["cited"]) for r in answered if r.get("cited")
    ]
    grounded = [r for r in answered if set(r.get("cited", [])) & set(r["expected"])]

    return {
        "questions": len(results),
        "recall@1": mean([recall_at(r, 1) for r in answerable]),
        "recall@3": mean([recall_at(r, 3) for r in answerable]),
        "recall@5": mean([recall_at(r, 5) for r in answerable]),
        "mrr": mean([reciprocal_rank(r) for r in answerable]),
        "answered_rate": len(answered) / len(answerable) if answerable else 0.0,
        "grounded_rate": len(grounded) / len(answerable) if answerable else 0.0,
        "citation_precision": mean(cited_precision),
        "refusal_rate": (
            sum(1 for r in unanswerable if r.get("status") in REFUSAL_STATUSES) / len(unanswerable)
            if unanswerable else 0.0
        ),
        "llm_skipped_unanswerable": (
            sum(1 for r in unanswerable if r.get("status") == "NO_RELEVANT_REVIEWS") / len(unanswerable)
            if unanswerable else 0.0
        ),
        "errors": sum(1 for r in results if r.get("status") == "ERROR"),
        "latency_p50_ms": percentile([r.get("latencyMs", 0) for r in results], 50),
        "latency_p95_ms": percentile([r.get("latencyMs", 0) for r in results], 95),
        "cost_total_usd": sum(float(r.get("estimatedCost", 0) or 0) for r in results),
        "cost_per_question_usd": mean([float(r.get("estimatedCost", 0) or 0) for r in results]),
        "input_tokens_avg": mean([r.get("inputTokens", 0) for r in results]),
        "min_similarity": min_similarity,
    }


def threshold_sweep(report: dict) -> list[dict]:
    """기준 유사도를 바꿨을 때: 답할 수 있는 질문을 놓치는 비율 vs 답 없는 질문에서 LLM 호출을 막는 비율."""
    results = report["results"]
    answerable = [r for r in results if r["type"] in ANSWERABLE]
    unanswerable = [r for r in results if r["type"] in UNANSWERABLE]
    rows = []
    for t in THRESHOLDS:
        kept = [r for r in answerable if any(h["similarity"] >= t and h["key"] in r["expected"] for h in r["retrieved"])]
        blocked = [r for r in unanswerable if top_similarity(r) < t]
        rows.append({
            "threshold": t,
            "answerable_kept": len(kept) / len(answerable) if answerable else 0.0,
            "unanswerable_blocked": len(blocked) / len(unanswerable) if unanswerable else 0.0,
        })
    return rows


LABELS = [
    ("recall@1", "검색 Recall@1", "pct"),
    ("recall@3", "검색 Recall@3", "pct"),
    ("recall@5", "검색 Recall@5", "pct"),
    ("mrr", "검색 MRR", "num"),
    ("answered_rate", "답할 수 있는 질문 중 답변", "pct"),
    ("grounded_rate", "정답 독후감을 근거로 인용", "pct"),
    ("citation_precision", "인용 정확도", "pct"),
    ("refusal_rate", "답 없는 질문에 답하지 않음", "pct"),
    ("llm_skipped_unanswerable", "답 없는 질문에서 LLM 호출 생략", "pct"),
    ("errors", "오류", "int"),
    ("latency_p50_ms", "응답 시간 p50 (ms)", "int"),
    ("latency_p95_ms", "응답 시간 p95 (ms)", "int"),
    ("cost_per_question_usd", "질문당 예상 비용 (USD)", "usd"),
    ("input_tokens_avg", "질문당 입력 토큰", "int"),
]


def fmt(value: float, kind: str) -> str:
    if kind == "pct":
        return f"{value * 100:.1f}%"
    if kind == "num":
        return f"{value:.3f}"
    if kind == "usd":
        return f"${value:.5f}"
    return f"{value:,.0f}"


def render(reports: list[tuple[str, dict]]) -> str:
    lines = ["# AI 독서 도우미 평가 결과", ""]
    for name, report in reports:
        c = report["config"]
        lines.append(
            f"- `{name}`: 데이터 {report['dataset']}, 임베딩 {c['embeddingModel']}, 답변 {c['chatModel']}, "
            f"프롬프트 {c['promptVersion']}, 청크 {c['chunkMaxChars']}자, top-k {c['retrievalTopK']}, "
            f"기준 유사도 {c['minSimilarity']}"
        )
    lines.append("")

    computed = [metrics(report) for _, report in reports]
    header = "| 지표 | " + " | ".join(name for name, _ in reports) + (" | 변화 |" if len(reports) == 2 else " |")
    lines += [header, "|---" * (len(reports) + 1 + (1 if len(reports) == 2 else 0)) + "|"]
    for key, label, kind in LABELS:
        cells = [fmt(m[key], kind) for m in computed]
        row = f"| {label} | " + " | ".join(cells)
        if len(reports) == 2:
            delta = computed[1][key] - computed[0][key]
            sign = "+" if delta > 0 else ""
            row += f" | {sign}{fmt(delta, kind)}"
        lines.append(row + " |")

    name, latest = reports[-1]
    lines += ["", f"## 기준 유사도 조정 (`{name}`)", "",
              "| 기준 | 답할 수 있는 질문 유지 | 답 없는 질문에서 LLM 생략 |", "|---|---|---|"]
    for row in threshold_sweep(latest):
        lines.append(f"| {row['threshold']:.2f} | {row['answerable_kept'] * 100:.1f}% | {row['unanswerable_blocked'] * 100:.1f}% |")

    misses = [r for r in latest["results"] if r["type"] in ANSWERABLE and r.get("status") != "ANSWERED"]
    wrong = [r for r in latest["results"] if r["type"] in UNANSWERABLE and r.get("status") == "ANSWERED"]
    if misses or wrong:
        lines += ["", "## 살펴볼 질문", ""]
        for r in misses:
            lines.append(f"- {r['id']} ({r['type']}) 답하지 못함 ({r.get('status')}): {r['question']}")
        for r in wrong:
            lines.append(f"- {r['id']} ({r['type']}) 답이 없어야 하는데 답함: {r['question']}")
    return "\n".join(lines) + "\n"


def main() -> None:
    parser = argparse.ArgumentParser(description="AI 독서 도우미 평가 리포트")
    parser.add_argument("reports", nargs="+", help="결과 JSON (1개: 단독, 2개: 전후 비교)")
    parser.add_argument("--out", help="Markdown 으로 저장할 경로")
    args = parser.parse_args()
    if len(args.reports) > 2:
        parser.error("결과 파일은 1개 또는 2개만 받습니다")
    reports = [(Path(path).stem, load(path)) for path in args.reports]
    text = render(reports)
    if args.out:
        Path(args.out).write_text(text, encoding="utf-8")
    # 한글 Windows 콘솔(cp949)에서도 깨지지 않게 UTF-8 로 출력한다
    sys.stdout.reconfigure(encoding="utf-8")
    print(text)


if __name__ == "__main__":
    main()
