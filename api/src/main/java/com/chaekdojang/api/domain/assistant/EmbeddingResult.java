package com.chaekdojang.api.domain.assistant;

import java.util.List;

/** 임베딩 결과. vectors 는 입력과 같은 순서이고, inputTokens 는 여러 번 나눠 보낸 경우 합계다. */
public record EmbeddingResult(List<float[]> vectors, String model, long inputTokens, long latencyMs) {}
