package com.chaekdojang.api.domain.assistant;

import com.chaekdojang.api.domain.assistant.AiCallException.Reason;
import com.chaekdojang.api.domain.review.ai.ReviewAiSummaryProperties;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;
import java.util.Map;

/**
 * OpenAI Responses API 로 답변을 만든다. 답 모양은 JSON 스키마로 강제하고,
 * 토큰 수와 걸린 시간을 함께 돌려줘 비용·지연 기록에 쓴다.
 */
@Component
@RequiredArgsConstructor
public class OpenAiResponsesClient {

    private final WebClient webClient;
    private final ReviewAiSummaryProperties openAi;
    private final ReadingAssistantProperties properties;

    public LlmResult generate(
            String systemPrompt, String userInput, String schemaName,
            Map<String, Object> schema, int maxOutputTokens) {
        if (maxOutputTokens <= 0) throw new IllegalArgumentException("maxOutputTokens must be positive.");
        ensureConfigured();
        long started = System.nanoTime();
        JsonNode response;
        try {
            response = webClient.post()
                    .uri(openAi.getApiUrl())
                    .header("Authorization", "Bearer " + openAi.getApiKey())
                    .header("Content-Type", "application/json")
                    .bodyValue(requestBody(systemPrompt, userInput, schemaName, schema, maxOutputTokens))
                    .retrieve()
                    .bodyToMono(JsonNode.class)
                    .block(properties.getTimeout());
        } catch (RuntimeException e) {
            throw AiCallException.from(e);
        }
        long latencyMs = (System.nanoTime() - started) / 1_000_000;
        if (response == null) throw invalid("OpenAI response is empty.");
        // 출력 토큰 상한에 걸리면 JSON 이 중간에 잘리므로 쓰지 않는다
        if ("incomplete".equals(response.path("status").asText())) {
            throw invalid("OpenAI response is incomplete: "
                    + response.path("incomplete_details").path("reason").asText("unknown"));
        }
        return new LlmResult(
                extractText(response),
                response.path("model").asText(properties.getChatModel()),
                usage(response, "input_tokens"),
                usage(response, "output_tokens"),
                latencyMs);
    }

    private void ensureConfigured() {
        if (!properties.isEnabled()) {
            throw new AiCallException(Reason.NOT_CONFIGURED, "Reading assistant is disabled.");
        }
        if (openAi.getApiKey() == null || openAi.getApiKey().isBlank()) {
            throw new AiCallException(Reason.NOT_CONFIGURED, "OPENAI_API_KEY is not configured.");
        }
        if (properties.getChatModel() == null || properties.getChatModel().isBlank()) {
            throw new AiCallException(Reason.NOT_CONFIGURED, "Reading assistant chat model is not configured.");
        }
    }

    private Map<String, Object> requestBody(
            String systemPrompt, String userInput, String schemaName,
            Map<String, Object> schema, int maxOutputTokens) {
        return Map.of(
                "model", properties.getChatModel(),
                "input", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", userInput)),
                "text", Map.of("format", Map.of(
                        "type", "json_schema", "name", schemaName,
                        "strict", true, "schema", schema)),
                "max_output_tokens", maxOutputTokens);
    }

    private String extractText(JsonNode response) {
        JsonNode output = response.path("output");
        if (output.isArray()) {
            for (JsonNode item : output) {
                JsonNode contents = item.path("content");
                if (!contents.isArray()) continue;
                for (JsonNode content : contents) {
                    JsonNode text = content.path("text");
                    if (text.isTextual() && !text.asText().isBlank()) return text.asText();
                }
            }
        }
        JsonNode outputText = response.path("output_text");
        if (outputText.isTextual() && !outputText.asText().isBlank()) return outputText.asText();
        throw invalid("OpenAI response did not contain output text.");
    }

    private long usage(JsonNode response, String field) {
        return Math.max(0, response.path("usage").path(field).asLong(0));
    }

    private AiCallException invalid(String message) {
        return new AiCallException(Reason.INVALID_RESPONSE, message);
    }
}
