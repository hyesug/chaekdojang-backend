package com.chaekdojang.api.domain.assistant;

import com.chaekdojang.api.domain.assistant.AiCallException.Reason;
import com.chaekdojang.api.domain.review.ai.ReviewAiSummaryProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * 문장 여러 개를 OpenAI 임베딩 API 로 숫자 벡터로 바꾼다. 문장마다 따로 부르지 않고 묶어서 보낸다.
 * 1536차원 벡터 여러 개는 JSON 으로 수백 KB 를 넘으므로, 공용 WebClient 의 기본 응답 버퍼(256KB) 대신
 * max-response-size 를 쓰는 전용 WebClient 를 만든다.
 */
@Component
public class OpenAiEmbeddingClient {

    private final WebClient webClient;
    private final ReviewAiSummaryProperties openAi;
    private final ReadingAssistantProperties properties;

    public OpenAiEmbeddingClient(
            WebClient.Builder webClientBuilder,
            ReviewAiSummaryProperties openAi,
            ReadingAssistantProperties properties) {
        int maxBytes = Math.toIntExact(properties.getMaxResponseSize().toBytes());
        this.webClient = webClientBuilder.clone()
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(maxBytes))
                .build();
        this.openAi = openAi;
        this.properties = properties;
    }

    public EmbeddingResult embed(List<String> inputs) {
        if (inputs.isEmpty()) return new EmbeddingResult(List.of(), properties.getEmbeddingModel(), 0, 0);
        if (inputs.stream().anyMatch(input -> input == null || input.isBlank())) {
            throw new IllegalArgumentException("Embedding input must not be blank.");
        }
        ensureConfigured();
        long started = System.nanoTime();
        int batchSize = Math.max(1, properties.getEmbeddingBatchSize());
        List<float[]> vectors = new ArrayList<>(inputs.size());
        long inputTokens = 0;
        String model = properties.getEmbeddingModel();
        for (int from = 0; from < inputs.size(); from += batchSize) {
            List<String> batch = inputs.subList(from, Math.min(inputs.size(), from + batchSize));
            JsonNode response = call(batch);
            vectors.addAll(parseVectors(response, batch.size()));
            inputTokens += Math.max(0, response.path("usage").path("prompt_tokens").asLong(0));
            model = response.path("model").asText(model);
        }
        return new EmbeddingResult(List.copyOf(vectors), model, inputTokens, (System.nanoTime() - started) / 1_000_000);
    }

    private void ensureConfigured() {
        if (!properties.isEnabled()) {
            throw new AiCallException(Reason.NOT_CONFIGURED, "Reading assistant is disabled.");
        }
        if (openAi.getApiKey() == null || openAi.getApiKey().isBlank()) {
            throw new AiCallException(Reason.NOT_CONFIGURED, "OPENAI_API_KEY is not configured.");
        }
        if (properties.getEmbeddingModel() == null || properties.getEmbeddingModel().isBlank()) {
            throw new AiCallException(Reason.NOT_CONFIGURED, "Reading assistant embedding model is not configured.");
        }
    }

    private JsonNode call(List<String> batch) {
        JsonNode response;
        try {
            response = webClient.post()
                    .uri(properties.getEmbeddingsUrl())
                    .header("Authorization", "Bearer " + openAi.getApiKey())
                    .header("Content-Type", "application/json")
                    .bodyValue(Map.of("model", properties.getEmbeddingModel(), "input", batch))
                    .retrieve()
                    .bodyToMono(JsonNode.class)
                    .block(properties.getTimeout());
        } catch (RuntimeException e) {
            throw AiCallException.from(e);
        }
        if (response == null) throw invalid("OpenAI embedding response is empty.");
        return response;
    }

    /** 응답의 index 로 입력 순서를 되찾고, 개수·차원·숫자 여부를 확인한다. */
    private List<float[]> parseVectors(JsonNode response, int expectedCount) {
        JsonNode data = response.path("data");
        if (!data.isArray() || data.size() != expectedCount) {
            throw invalid("Expected " + expectedCount + " embeddings but got " + data.size() + ".");
        }
        float[][] ordered = new float[expectedCount][];
        for (JsonNode item : data) {
            int index = item.path("index").asInt(-1);
            if (index < 0 || index >= expectedCount || ordered[index] != null) {
                throw invalid("Embedding index is invalid: " + index);
            }
            ordered[index] = toVector(item.path("embedding"));
        }
        return Arrays.asList(ordered);
    }

    private float[] toVector(JsonNode embedding) {
        int dimensions = properties.getEmbeddingDimensions();
        if (!embedding.isArray() || embedding.size() != dimensions) {
            throw invalid("Embedding must have " + dimensions + " dimensions but had " + embedding.size() + ".");
        }
        float[] vector = new float[dimensions];
        for (int i = 0; i < dimensions; i++) {
            JsonNode value = embedding.get(i);
            if (!value.isNumber() || !Double.isFinite(value.asDouble())) {
                throw invalid("Embedding contains a non-numeric value.");
            }
            vector[i] = value.floatValue();
        }
        return vector;
    }

    private AiCallException invalid(String message) {
        return new AiCallException(Reason.INVALID_RESPONSE, message);
    }
}
