package com.chaekdojang.api.domain.assistant;

import com.chaekdojang.api.domain.assistant.AiCallException.Reason;
import com.chaekdojang.api.domain.assistant.FakeOpenAiServer.Reply;
import com.chaekdojang.api.domain.review.ai.ReviewAiSummaryProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class OpenAiResponsesClientTest {

    private static final Map<String, Object> SCHEMA = Map.of(
            "type", "object",
            "additionalProperties", false,
            "properties", Map.of("answer", Map.of("type", "string")),
            "required", List.of("answer"));

    private final ObjectMapper objectMapper = new ObjectMapper();
    private FakeOpenAiServer server;
    private ReviewAiSummaryProperties openAi;
    private ReadingAssistantProperties properties;
    private OpenAiResponsesClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = new FakeOpenAiServer();
        openAi = new ReviewAiSummaryProperties();
        openAi.setApiKey("test-key");
        openAi.setApiUrl(server.url("/v1/responses"));
        properties = new ReadingAssistantProperties();
        properties.setEnabled(true);
        properties.setChatModel("test-chat-model");
        properties.setTimeout(Duration.ofSeconds(5));
        client = new OpenAiResponsesClient(WebClient.create(), openAi, properties);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void returnsTextWithTokenUsageAndSendsJsonSchemaRequest() throws Exception {
        server.reply(Reply.ok("""
                {"status":"completed","model":"test-chat-model-2026",
                 "output":[{"type":"message","content":[{"type":"output_text","text":"{\\"answer\\":\\"좋았어요\\"}"}]}],
                 "usage":{"input_tokens":120,"output_tokens":15}}
                """));

        LlmResult result = client.generate("시스템 지시", "질문", "assistant_answer", SCHEMA, 300);

        assertThat(result.text()).isEqualTo("{\"answer\":\"좋았어요\"}");
        assertThat(result.model()).isEqualTo("test-chat-model-2026");
        assertThat(result.inputTokens()).isEqualTo(120);
        assertThat(result.outputTokens()).isEqualTo(15);
        assertThat(result.latencyMs()).isGreaterThanOrEqualTo(0);

        assertThat(server.lastAuthorization()).isEqualTo("Bearer test-key");
        JsonNode sent = objectMapper.readTree(server.requestBodies().get(0));
        assertThat(sent.path("model").asText()).isEqualTo("test-chat-model");
        assertThat(sent.path("max_output_tokens").asInt()).isEqualTo(300);
        assertThat(sent.path("text").path("format").path("type").asText()).isEqualTo("json_schema");
        assertThat(sent.path("text").path("format").path("strict").asBoolean()).isTrue();
        assertThat(sent.path("input").get(0).path("role").asText()).isEqualTo("system");
        assertThat(sent.path("input").get(1).path("content").asText()).isEqualTo("질문");
    }

    @Test
    void doesNotCallApiWhenFeatureIsDisabled() {
        properties.setEnabled(false);

        assertReason(() -> client.generate("s", "q", "n", SCHEMA, 100), Reason.NOT_CONFIGURED);
        assertThat(server.requestCount()).isZero();
    }

    @Test
    void doesNotCallApiWithoutKey() {
        openAi.setApiKey(" ");

        assertReason(() -> client.generate("s", "q", "n", SCHEMA, 100), Reason.NOT_CONFIGURED);
        assertThat(server.requestCount()).isZero();
    }

    @Test
    void classifiesHttpErrorsForRetryDecisions() {
        server.reply(new Reply(500, "{\"error\":{}}", 0));
        AiCallException serverError = assertReason(() -> client.generate("s", "q", "n", SCHEMA, 100), Reason.SERVER_ERROR);
        assertThat(serverError.isRetryable()).isTrue();

        server.reply(new Reply(429, "{\"error\":{}}", 0));
        assertThat(assertReason(() -> client.generate("s", "q", "n", SCHEMA, 100), Reason.RATE_LIMITED).isRetryable()).isTrue();

        server.reply(new Reply(400, "{\"error\":{}}", 0));
        AiCallException clientError = assertReason(() -> client.generate("s", "q", "n", SCHEMA, 100), Reason.CLIENT_ERROR);
        assertThat(clientError.isRetryable()).isFalse();
        assertThat(clientError.getMessage()).doesNotContain("test-key");
    }

    @Test
    void timesOutWhenApiIsSlow() {
        properties.setTimeout(Duration.ofMillis(200));
        server.reply(new Reply(200, "{}", 2_000));

        assertReason(() -> client.generate("s", "q", "n", SCHEMA, 100), Reason.TIMEOUT);
    }

    @Test
    void rejectsIncompleteResponseBecauseJsonMayBeCutOff() {
        server.reply(Reply.ok("""
                {"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"},
                 "output":[{"content":[{"type":"output_text","text":"{\\"answer\\":\\"잘"}]}]}
                """));

        AiCallException error = assertReason(() -> client.generate("s", "q", "n", SCHEMA, 100), Reason.INVALID_RESPONSE);
        assertThat(error.getMessage()).contains("max_output_tokens");
    }

    @Test
    void rejectsResponseWithoutOutputText() {
        server.reply(Reply.ok("{\"status\":\"completed\",\"output\":[]}"));

        assertReason(() -> client.generate("s", "q", "n", SCHEMA, 100), Reason.INVALID_RESPONSE);
    }

    private AiCallException assertReason(Runnable call, Reason reason) {
        Throwable thrown = catchThrowable(call::run);
        assertThat(thrown).isInstanceOf(AiCallException.class);
        AiCallException error = (AiCallException) thrown;
        assertThat(error.getReason()).isEqualTo(reason);
        return error;
    }
}
