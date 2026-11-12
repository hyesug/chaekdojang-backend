package com.chaekdojang.api.domain.feedback;

import com.chaekdojang.api.domain.feedback.dto.FeedbackResult;
import com.chaekdojang.api.domain.feedback.dto.ProofreadCorrection;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class OpenAiFeedbackClient {
    private final WebClient webClient;
    private final ObjectMapper objectMapper;
    private final FeedbackProperties properties;

    public FeedbackResult createFeedback(String content) {
        if (properties.getApiKey() == null || properties.getApiKey().isBlank()) {
            throw new IllegalStateException("OPENAI_API_KEY is not configured.");
        }
        if (properties.getModel() == null || properties.getModel().isBlank()) {
            throw new IllegalStateException("OPENAI_REVIEW_SUMMARY_MODEL or LLM_MODEL is not configured.");
        }

        RuntimeException lastError = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return parseFeedback(callOpenAi(content));
            } catch (FeedbackFormatException e) {
                lastError = e;
            }
        }
        throw lastError != null ? lastError : new IllegalStateException("Feedback generation failed.");
    }

    /** 맞춤법·띄어쓰기 교정 — 고칠 구간 목록만 받는다(본문 전체를 다시 쓰게 하면 출력 토큰이 본문 길이만큼 든다) */
    public List<ProofreadCorrection> proofread(String content) {
        if (properties.getApiKey() == null || properties.getApiKey().isBlank()) {
            throw new IllegalStateException("OPENAI_API_KEY is not configured.");
        }
        String model = properties.getProofreadModel() == null || properties.getProofreadModel().isBlank()
                ? properties.getModel()
                : properties.getProofreadModel();
        if (model == null || model.isBlank()) {
            throw new IllegalStateException("PROOFREAD_MODEL or LLM_MODEL is not configured.");
        }
        JsonNode response = webClient.post()
                .uri(properties.getApiUrl())
                .header("Authorization", "Bearer " + properties.getApiKey())
                .header("Content-Type", "application/json")
                .bodyValue(proofreadRequestBody(model, content))
                .retrieve()
                .bodyToMono(JsonNode.class)
                .block(properties.getTimeout());
        try {
            JsonNode corrections = objectMapper.readTree(extractText(response)).path("corrections");
            if (!corrections.isArray()) {
                throw new IllegalStateException("Proofread result has no corrections array.");
            }
            return objectMapper.readerForListOf(ProofreadCorrection.class).readValue(corrections);
        } catch (Exception e) {
            throw new IllegalStateException("Proofread JSON parsing failed: " + e.getMessage(), e);
        }
    }

    private Map<String, Object> proofreadRequestBody(String model, String content) {
        Map<String, Object> correction = Map.of(
                "type", "object",
                "additionalProperties", false,
                "properties", Map.of(
                        "before", Map.of("type", "string"),
                        "after", Map.of("type", "string"),
                        "kind", Map.of("type", "string", "enum", List.of("맞춤법", "띄어쓰기", "문장부호"))
                ),
                "required", List.of("before", "after", "kind")
        );
        return Map.of(
                "model", model,
                "input", List.of(
                        Map.of("role", "system", "content", ProofreadPrompt.SYSTEM_PROMPT),
                        Map.of("role", "user", "content", "<글>\n" + content + "\n</글>")
                ),
                "text", Map.of(
                        "format", Map.of(
                                "type", "json_schema",
                                "name", "proofread",
                                "strict", true,
                                "schema", Map.of(
                                        "type", "object",
                                        "additionalProperties", false,
                                        "properties", Map.of(
                                                "corrections", Map.of(
                                                        "type", "array",
                                                        "maxItems", 30,
                                                        "items", correction
                                                )
                                        ),
                                        "required", List.of("corrections")
                                )
                        )
                ),
                "max_output_tokens", properties.getProofreadMaxTokens()
        );
    }

    private JsonNode callOpenAi(String content) {
        return webClient.post()
                .uri(properties.getApiUrl())
                .header("Authorization", "Bearer " + properties.getApiKey())
                .header("Content-Type", "application/json")
                .bodyValue(requestBody(content))
                .retrieve()
                .bodyToMono(JsonNode.class)
                .block(properties.getTimeout());
    }

    private Map<String, Object> requestBody(String content) {
        return Map.of(
                "model", properties.getModel(),
                "input", List.of(
                        Map.of(
                                "role", "system",
                                "content", FeedbackPrompt.SYSTEM_PROMPT
                        ),
                        Map.of(
                                "role", "user",
                                "content", "<독후감>\n" + content + "\n</독후감>"
                        )
                ),
                "text", Map.of(
                        "format", Map.of(
                                "type", "json_schema",
                                "name", "review_feedback",
                                "strict", true,
                                "schema", feedbackSchema()
                        )
                ),
                "max_output_tokens", properties.getMaxTokens()
        );
    }

    private Map<String, Object> feedbackSchema() {
        Map<String, Object> nullableString = Map.of("type", List.of("string", "null"));
        return Map.of(
                "type", "object",
                "additionalProperties", false,
                "properties", Map.of(
                        "not_review", Map.of("type", "boolean"),
                        "message", nullableString,
                        "core_theme", nullableString,
                        "strengths", Map.of(
                                "type", "array",
                                "minItems", 0,
                                "maxItems", 2,
                                "items", Map.of("type", "string")
                        ),
                        "improvements", Map.of(
                                "type", "array",
                                "minItems", 0,
                                "maxItems", 2,
                                "items", Map.of(
                                        "type", "object",
                                        "additionalProperties", false,
                                        "properties", Map.of(
                                                "point", Map.of("type", "string"),
                                                "before", Map.of("type", "string"),
                                                "direction", Map.of("type", "string"),
                                                "after", Map.of("type", "string"),
                                                "reason", Map.of("type", "string")
                                        ),
                                        "required", List.of("point", "before", "direction", "after", "reason")
                                )
                        ),
                        "sentence_examples", Map.of(
                                "type", "array",
                                "minItems", 0,
                                "maxItems", 2,
                                "items", Map.of(
                                        "type", "object",
                                        "additionalProperties", false,
                                        "properties", Map.of(
                                                "before", Map.of("type", "string"),
                                                "after", Map.of("type", "string")
                                        ),
                                        "required", List.of("before", "after")
                                )
                        ),
                        "title_suggestions", Map.of(
                                "type", "array",
                                "minItems", 0,
                                "maxItems", 3,
                                "items", Map.of("type", "string")
                        ),
                        "deep_question", nullableString
                ),
                "required", List.of(
                        "not_review",
                        "message",
                        "core_theme",
                        "strengths",
                        "improvements",
                        "sentence_examples",
                        "title_suggestions",
                        "deep_question"
                )
        );
    }

    private FeedbackResult parseFeedback(JsonNode response) {
        String text = extractText(response);
        try {
            FeedbackResult result = objectMapper.readValue(text, FeedbackResult.class);
            validate(result);
            return result;
        } catch (Exception e) {
            throw new FeedbackFormatException("Feedback JSON parsing failed: " + e.getMessage(), e);
        }
    }

    private String extractText(JsonNode response) {
        if (response == null) {
            throw new IllegalStateException("OpenAI response is empty.");
        }
        if ("incomplete".equals(response.path("status").asText())) {
            throw new IllegalStateException("OpenAI response was incomplete: " + response.path("incomplete_details"));
        }
        JsonNode output = response.path("output");
        if (output.isArray()) {
            for (JsonNode outputItem : output) {
                JsonNode content = outputItem.path("content");
                if (!content.isArray()) continue;
                for (JsonNode contentItem : content) {
                    JsonNode text = contentItem.path("text");
                    if (text.isTextual() && !text.asText().isBlank()) {
                        return text.asText();
                    }
                }
            }
        }
        JsonNode outputText = response.path("output_text");
        if (outputText.isTextual() && !outputText.asText().isBlank()) {
            return outputText.asText();
        }
        throw new IllegalStateException("OpenAI response did not contain output text.");
    }

    private void validate(FeedbackResult result) {
        if (result == null) {
            throw new IllegalStateException("Feedback result is empty.");
        }
        if (result.notReview()) {
            if (isBlank(result.message())) {
                throw new IllegalStateException("not_review feedback must include message.");
            }
            return;
        }
        if (isBlank(result.coreTheme())
                || result.strengths() == null || result.strengths().size() < 2
                || result.improvements() == null || result.improvements().size() < 2
                || result.sentenceExamples() == null || result.sentenceExamples().isEmpty()
                || result.titleSuggestions() == null || result.titleSuggestions().size() < 2
                || isBlank(result.deepQuestion())) {
            throw new IllegalStateException("Feedback result does not match required schema.");
        }
        result.improvements().forEach(improvement -> {
            if (isBlank(improvement.point())
                    || isBlank(improvement.before())
                    || isBlank(improvement.direction())
                    || isBlank(improvement.after())
                    || isBlank(improvement.reason())) {
                throw new IllegalStateException("Improvement must include point, before, direction, after, and reason.");
            }
            if (normalizeForComparison(improvement.before()).equals(normalizeForComparison(improvement.after()))) {
                throw new IllegalStateException("Improvement before and after must be different.");
            }
        });
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String normalizeForComparison(String value) {
        return value == null
                ? ""
                : value.replaceAll("[\\s\\p{Punct}·…]+", "").trim();
    }

    private static class FeedbackFormatException extends RuntimeException {
        FeedbackFormatException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
