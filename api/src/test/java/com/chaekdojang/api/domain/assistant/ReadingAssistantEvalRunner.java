package com.chaekdojang.api.domain.assistant;

import com.chaekdojang.api.domain.assistant.ReviewIndexStore.ChunkHit;
import com.chaekdojang.api.domain.assistant.dto.AssistantAnswerResponse;
import com.chaekdojang.api.domain.book.Book;
import com.chaekdojang.api.domain.book.BookRepository;
import com.chaekdojang.api.domain.book.BookSource;
import com.chaekdojang.api.domain.review.Review;
import com.chaekdojang.api.domain.review.ReviewRepository;
import com.chaekdojang.api.domain.user.User;
import com.chaekdojang.api.domain.user.UserRepository;
import com.chaekdojang.api.global.exception.CustomException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 평가 세트(src/test/resources/eval/reading-assistant-eval.json)로 실제 OpenAI 를 써서 색인·검색·답변을 돌리고
 * 질문별 결과를 build/eval/ 에 JSON 으로 남긴다. 지표 계산과 전후 비교는 eval/reading-assistant/report.py 가 한다.
 *
 * <p>비용이 들고 키가 필요해 평소 테스트에서는 돌지 않는다. 실행:
 * READING_ASSISTANT_EVAL=true OPENAI_API_KEY=... ./gradlew test --tests '*ReadingAssistantEvalRunner'
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@EnabledIfEnvironmentVariable(named = "READING_ASSISTANT_EVAL", matches = "true")
class ReadingAssistantEvalRunner {

    private static final int RETRIEVAL_DEPTH = 10;

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("app.ai-summary.api-key", () -> System.getenv("OPENAI_API_KEY"));
        registry.add("app.ai-summary.enabled", () -> "false");
        registry.add("app.book-theme.enabled", () -> "false");
        registry.add("app.reading-assistant.enabled", () -> "true");
        registry.add("app.reading-assistant.scheduler-enabled", () -> "false");
        registry.add("app.reading-assistant.daily-question-limit", () -> "0");
    }

    @Autowired ReadingAssistantService assistant;
    @Autowired ReviewIndexer indexer;
    @Autowired ReviewIndexStore indexStore;
    @Autowired OpenAiEmbeddingClient embeddingClient;
    @Autowired ReadingAssistantProperties properties;
    @Autowired UserRepository users;
    @Autowired BookRepository books;
    @Autowired ReviewRepository reviews;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;

    @Test
    void runEvaluation() throws Exception {
        JsonNode dataset;
        try (InputStream in = getClass().getResourceAsStream("/eval/reading-assistant-eval.json")) {
            dataset = objectMapper.readTree(in);
        }
        Map<String, Long> userIds = new HashMap<>();
        Map<Long, String> reviewKeys = new HashMap<>();
        Map<String, String> reviewOwner = new HashMap<>();
        for (JsonNode userNode : dataset.path("users")) {
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            User user = users.save(User.create("eval-" + suffix + "@test.com", "평가" + suffix, null));
            userIds.put(userNode.path("key").asText(), user.getId());
            for (JsonNode reviewNode : userNode.path("reviews")) {
                Book book = books.save(Book.builder().title(reviewNode.path("book").asText())
                        .author(reviewNode.path("author").asText()).source(BookSource.KAKAO).build());
                Review review = reviews.save(Review.builder().author(user).book(book)
                        .content(reviewNode.path("content").asText()).rating(reviewNode.path("rating").asInt()).build());
                reviewKeys.put(review.getId(), reviewNode.path("key").asText());
                reviewOwner.put(reviewNode.path("key").asText(), userNode.path("key").asText());
            }
            assistant.activate(user.getId());
        }
        for (int run = 0; run < 20; run++) {
            ReviewIndexer.RunResult result = indexer.runOnce();
            if (result.indexed() == 0 && result.failed() == 0) break;
        }

        ArrayNode results = objectMapper.createArrayNode();
        for (JsonNode questionNode : dataset.path("questions")) {
            String userKey = questionNode.path("user").asText();
            long userId = userIds.get(userKey);
            String question = questionNode.path("question").asText();

            float[] vector = embeddingClient.embed(List.of(question)).vectors().get(0);
            List<ChunkHit> hits = indexStore.search(userId, vector, RETRIEVAL_DEPTH);

            ObjectNode result = results.addObject();
            result.put("id", questionNode.path("id").asText());
            result.put("user", userKey);
            result.put("type", questionNode.path("type").asText());
            result.put("question", question);
            result.set("expected", questionNode.path("expected"));
            ArrayNode retrieved = result.putArray("retrieved");
            for (ChunkHit hit : hits) {
                String key = reviewKeys.get(hit.reviewId());
                // 다른 사용자의 글이 검색되면 평가를 실패시킨다 — 격리는 품질 지표가 아니라 지켜야 할 조건이다
                assertThat(reviewOwner.get(key)).as("검색 결과 격리: %s", question).isEqualTo(userKey);
                retrieved.addObject().put("key", key).put("similarity", hit.similarity());
            }

            long started = System.nanoTime();
            try {
                AssistantAnswerResponse answer = assistant.ask(userId, question, AssistantScope.MINE);
                result.put("status", answer.status().name());
                result.put("answer", answer.answer());
                ArrayNode cited = result.putArray("cited");
                answer.sources().stream().filter(AssistantAnswerResponse.Source::cited)
                        .forEach(source -> cited.add(reviewKeys.get(source.reviewId())));
            } catch (CustomException e) {
                result.put("status", "ERROR");
                result.put("error", e.getErrorCode().name());
            }
            result.put("latencyMs", (System.nanoTime() - started) / 1_000_000);
            jdbc.query("""
                    SELECT embedding_tokens, input_tokens, output_tokens, estimated_cost, retrieval_ms, generation_ms, total_ms
                    FROM reading_assistant_queries WHERE user_id = ? ORDER BY id DESC LIMIT 1
                    """, rs -> {
                result.put("embeddingTokens", rs.getLong("embedding_tokens"));
                result.put("inputTokens", rs.getLong("input_tokens"));
                result.put("outputTokens", rs.getLong("output_tokens"));
                result.put("estimatedCost", rs.getBigDecimal("estimated_cost"));
                result.put("retrievalMs", rs.getLong("retrieval_ms"));
                result.put("generationMs", rs.getLong("generation_ms"));
            }, userId);
        }

        ObjectNode report = objectMapper.createObjectNode();
        report.put("dataset", dataset.path("version").asText());
        report.put("createdAt", LocalDateTime.now().toString());
        ObjectNode config = report.putObject("config");
        config.put("embeddingModel", properties.getEmbeddingModel());
        config.put("chatModel", properties.getChatModel());
        config.put("promptVersion", AssistantPrompt.VERSION);
        config.put("chunkMaxChars", properties.getChunkMaxChars());
        config.put("retrievalTopK", properties.getRetrievalTopK());
        config.put("minSimilarity", properties.getMinSimilarity());
        report.set("results", results);

        Path dir = Path.of("build", "eval");
        Files.createDirectories(dir);
        String label = System.getenv().getOrDefault("READING_ASSISTANT_EVAL_LABEL", "run");
        Path file = dir.resolve("reading-assistant-" + label + "-"
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".json");
        objectMapper.copy().enable(SerializationFeature.INDENT_OUTPUT).writeValue(file.toFile(), report);
        System.out.println("reading-assistant eval report: " + file.toAbsolutePath());
    }
}
