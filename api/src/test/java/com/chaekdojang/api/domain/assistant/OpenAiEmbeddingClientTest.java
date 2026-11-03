package com.chaekdojang.api.domain.assistant;

import com.chaekdojang.api.domain.assistant.AiCallException.Reason;
import com.chaekdojang.api.domain.assistant.FakeOpenAiServer.Reply;
import com.chaekdojang.api.domain.review.ai.ReviewAiSummaryProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class OpenAiEmbeddingClientTest {

    private static final int DIMENSIONS = 8;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private FakeOpenAiServer server;
    private ReviewAiSummaryProperties openAi;
    private ReadingAssistantProperties properties;

    @BeforeEach
    void setUp() throws Exception {
        server = new FakeOpenAiServer();
        openAi = new ReviewAiSummaryProperties();
        openAi.setApiKey("test-key");
        properties = new ReadingAssistantProperties();
        properties.setEnabled(true);
        properties.setEmbeddingModel("test-embedding-model");
        properties.setEmbeddingDimensions(DIMENSIONS);
        properties.setEmbeddingsUrl(server.url("/v1/embeddings"));
        properties.setTimeout(Duration.ofSeconds(5));
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void embedsBatchInOneRequestAndRestoresInputOrder() throws Exception {
        // 응답이 index 순서와 다르게 와도 입력 순서대로 돌려준다
        server.handle(body -> Reply.ok(embeddingResponse(inputCount(body), DIMENSIONS, true, 11)));

        EmbeddingResult result = client().embed(List.of("첫 문장", "둘째 문장", "셋째 문장"));

        assertThat(server.requestCount()).isEqualTo(1);
        assertThat(result.vectors()).hasSize(3);
        assertThat(result.vectors().get(0)[0]).isEqualTo(0f);
        assertThat(result.vectors().get(1)[0]).isEqualTo(1f);
        assertThat(result.vectors().get(2)[0]).isEqualTo(2f);
        assertThat(result.inputTokens()).isEqualTo(11);
        assertThat(result.model()).isEqualTo("test-embedding-model");
        assertThat(server.lastAuthorization()).isEqualTo("Bearer test-key");
        JsonNode sent = objectMapper.readTree(server.requestBodies().get(0));
        assertThat(sent.path("model").asText()).isEqualTo("test-embedding-model");
        assertThat(sent.path("input")).hasSize(3);
    }

    @Test
    void splitsLargeInputIntoBatchesAndSumsTokens() {
        properties.setEmbeddingBatchSize(2);
        server.handle(body -> Reply.ok(embeddingResponse(inputCount(body), DIMENSIONS, false, 5)));

        EmbeddingResult result = client().embed(List.of("a", "b", "c", "d", "e"));

        assertThat(server.requestCount()).isEqualTo(3);
        assertThat(result.vectors()).hasSize(5);
        assertThat(result.inputTokens()).isEqualTo(15);
    }

    @Test
    void doesNotCallApiForEmptyInputOrWhenDisabled() {
        assertThat(client().embed(List.of()).vectors()).isEmpty();

        properties.setEnabled(false);
        assertReason(() -> client().embed(List.of("문장")), Reason.NOT_CONFIGURED);
        assertThat(server.requestCount()).isZero();
    }

    @Test
    void rejectsBlankInputBeforeCallingApi() {
        assertThatThrownBy(() -> client().embed(List.of("문장", " ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(server.requestCount()).isZero();
    }

    @Test
    void rejectsWrongDimensionsOrCount() {
        server.handle(body -> Reply.ok(embeddingResponse(inputCount(body), DIMENSIONS - 1, false, 1)));
        assertReason(() -> client().embed(List.of("문장")), Reason.INVALID_RESPONSE);

        server.handle(body -> Reply.ok(embeddingResponse(1, DIMENSIONS, false, 1)));
        assertReason(() -> client().embed(List.of("문장", "문장 둘")), Reason.INVALID_RESPONSE);
    }

    @Test
    void acceptsResponseLargerThanDefaultWebClientBuffer() {
        // 실제 차원(1536)으로 40개면 JSON 이 1MB 안팎이라 기본 버퍼 256KB 를 넘는다
        properties.setEmbeddingDimensions(1536);
        server.handle(body -> Reply.ok(embeddingResponse(inputCount(body), 1536, false, 1)));
        List<String> inputs = new ArrayList<>();
        for (int i = 0; i < 40; i++) inputs.add("문장 " + i);

        assertThat(client().embed(inputs).vectors()).hasSize(40);

        // 같은 응답을 256KB 상한으로 받으면 실패한다 — 전용 WebClient 를 둔 이유
        properties.setMaxResponseSize(DataSize.ofKilobytes(256));
        assertReason(() -> client().embed(inputs), Reason.INVALID_RESPONSE);
    }

    @Test
    void timesOutWhenApiIsSlow() {
        properties.setTimeout(Duration.ofMillis(200));
        server.reply(new Reply(200, "{}", 2_000));

        assertReason(() -> client().embed(List.of("문장")), Reason.TIMEOUT);
    }

    private OpenAiEmbeddingClient client() {
        return new OpenAiEmbeddingClient(WebClient.builder(), openAi, properties);
    }

    private int inputCount(String requestBody) {
        try {
            return objectMapper.readTree(requestBody).path("input").size();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** i 번째 벡터의 첫 값은 i 라서 순서를 확인할 수 있다. */
    private String embeddingResponse(int count, int dimensions, boolean reversed, int promptTokens) {
        ObjectNode root = objectMapper.createObjectNode();
        ArrayNode data = root.putArray("data");
        for (int n = 0; n < count; n++) {
            int index = reversed ? count - 1 - n : n;
            ObjectNode item = data.addObject();
            item.put("object", "embedding");
            item.put("index", index);
            ArrayNode embedding = item.putArray("embedding");
            embedding.add((double) index);
            for (int d = 1; d < dimensions; d++) embedding.add(0.0123456789 * d);
        }
        root.put("model", "test-embedding-model");
        root.putObject("usage").put("prompt_tokens", promptTokens).put("total_tokens", promptTokens);
        return root.toString();
    }

    private void assertReason(Runnable call, Reason reason) {
        Throwable thrown = catchThrowable(call::run);
        assertThat(thrown).isInstanceOf(AiCallException.class);
        assertThat(((AiCallException) thrown).getReason()).isEqualTo(reason);
    }
}
