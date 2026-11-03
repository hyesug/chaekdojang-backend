package com.chaekdojang.api.domain.assistant;

import java.util.List;

/**
 * 테스트용 결정적 임베딩. 공백을 뺀 글자 두 개씩(바이그램)을 1536칸에 해시해 세고 길이를 1로 맞춘다.
 * 실제 의미 임베딩은 아니지만 "겹치는 표현이 많을수록 가깝다"는 성질이 있어 검색·격리 흐름을 OpenAI 없이 검증할 수 있다.
 */
final class FakeEmbedding {

    static final int DIMENSIONS = 1536;

    private FakeEmbedding() {}

    static float[] of(String text) {
        float[] vector = new float[DIMENSIONS];
        String compact = text.replaceAll("\\s+", "");
        for (int i = 0; i + 1 < compact.length(); i++) {
            int bucket = Math.floorMod(compact.substring(i, i + 2).hashCode(), DIMENSIONS);
            vector[bucket] += 1f;
        }
        double norm = 0;
        for (float value : vector) norm += value * value;
        norm = Math.sqrt(norm);
        if (norm == 0) {
            vector[0] = 1f;
            return vector;
        }
        for (int i = 0; i < vector.length; i++) vector[i] = (float) (vector[i] / norm);
        return vector;
    }

    static EmbeddingResult result(List<String> inputs) {
        return new EmbeddingResult(inputs.stream().map(FakeEmbedding::of).toList(), "fake-embedding", inputs.size() * 10L, 1);
    }
}
