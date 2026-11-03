package com.chaekdojang.api.domain.assistant;

/** LLM 답변 한 번의 결과. text 는 요청한 JSON 스키마 모양의 문자열이고, 토큰·지연은 비용 기록에 쓴다. */
public record LlmResult(String text, String model, long inputTokens, long outputTokens, long latencyMs) {}
