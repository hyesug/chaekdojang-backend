package com.chaekdojang.api.domain.assistant;

import com.chaekdojang.api.domain.assistant.AiCallException.Reason;
import com.chaekdojang.api.domain.assistant.dto.AssistantAnswerResponse;
import com.chaekdojang.api.domain.book.Book;
import com.chaekdojang.api.domain.book.BookRepository;
import com.chaekdojang.api.domain.book.BookSource;
import com.chaekdojang.api.domain.review.Review;
import com.chaekdojang.api.domain.review.ReviewRepository;
import com.chaekdojang.api.domain.user.User;
import com.chaekdojang.api.domain.user.UserRepository;
import com.chaekdojang.api.global.exception.CustomException;
import com.chaekdojang.api.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 운영과 같은 PostgreSQL 17 + pgvector 컨테이너에 Flyway 마이그레이션을 전부 적용하고(ddl-auto=validate),
 * 색인 → 검색 → 답변 흐름과 사용자 격리를 검증한다. OpenAI 호출만 결정적인 가짜로 바꾼다.
 * Docker 가 없으면 건너뛴다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class ReadingAssistantIntegrationTest {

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
        registry.add("app.ai-summary.api-key", () -> "test-key");
        registry.add("app.ai-summary.enabled", () -> "false");
        registry.add("app.book-theme.enabled", () -> "false");
        registry.add("app.reading-assistant.enabled", () -> "true");
        registry.add("app.reading-assistant.scheduler-enabled", () -> "false");
        registry.add("app.reading-assistant.daily-question-limit", () -> "3");
    }

    @Autowired ReadingAssistantService assistant;
    @Autowired ReviewIndexer indexer;
    @Autowired UserRepository users;
    @Autowired BookRepository books;
    @Autowired ReviewRepository reviews;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;
    @Autowired MockMvc mvc;

    @MockitoBean OpenAiEmbeddingClient embeddingClient;
    @MockitoBean OpenAiResponsesClient responsesClient;

    private Book demian;
    private Book littlePrince;

    @BeforeEach
    void setUp() {
        reset(embeddingClient, responsesClient);
        when(embeddingClient.embed(anyList())).thenAnswer(call -> FakeEmbedding.result(call.getArgument(0)));
        answerWith("{\"answer\":\"알을 깨고 나오는 장면이 오래 남았다고 쓰셨어요 [1]\",\"answerable\":true,\"citedSources\":[1]}");
        demian = books.save(Book.builder().title("데미안").author("헤르만 헤세").source(BookSource.KAKAO).build());
        littlePrince = books.save(Book.builder().title("어린 왕자").author("생텍쥐페리").source(BookSource.KAKAO).build());
    }

    @Test
    void answersOnlyFromMyOwnReviews() {
        User me = user();
        User other = user();
        User notActivated = user();
        Review myDemian = review(me, demian, "데미안을 읽고 알을 깨고 나오는 장면이 오래 남았다. 나도 내 세계를 깨고 싶었다.");
        Review myPrince = review(me, littlePrince, "어린 왕자의 장미 이야기가 사랑과 책임을 다시 생각하게 했다.");
        review(other, demian, "데미안에서 알을 깨고 나오는 장면은 나에게 감흥이 없었다. 남의비밀문장");
        review(notActivated, demian, "데미안 알을 깨는 장면을 필사했다. 켜지않은사람문장");
        assistant.activate(me.getId());
        assistant.activate(other.getId());

        indexer.runOnce();

        assertThat(chunkCount(me)).isEqualTo(2);
        assertThat(chunkCount(other)).isEqualTo(1);
        assertThat(chunkCount(notActivated)).isZero();

        AssistantAnswerResponse answer = assistant.ask(me.getId(), "데미안에서 알을 깨고 나오는 장면에 대해 뭐라고 썼지?", AssistantScope.MINE);

        assertThat(answer.status()).isEqualTo(AssistantAnswerStatus.ANSWERED);
        assertThat(answer.sources()).isNotEmpty();
        assertThat(answer.sources()).extracting(AssistantAnswerResponse.Source::reviewId)
                .allMatch(id -> id.equals(myDemian.getId()) || id.equals(myPrince.getId()));
        assertThat(answer.sources().get(0).reviewId()).isEqualTo(myDemian.getId());
        assertThat(answer.sources().get(0).cited()).isTrue();
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(responsesClient).generate(anyString(), prompt.capture(), anyString(), anyMap(), anyInt());
        assertThat(prompt.getValue()).contains("데미안을 읽고").doesNotContain("남의비밀문장", "켜지않은사람문장");
    }

    @Test
    void reconcilesEditedAndDeletedReviews() {
        User me = user();
        Review demianReview = review(me, demian, "데미안을 읽고 알을 깨고 나오는 장면이 오래 남았다.");
        Review princeReview = review(me, littlePrince, "어린 왕자의 장미 이야기가 좋았다.");
        assistant.activate(me.getId());
        indexer.runOnce();

        tx.executeWithoutResult(status -> {
            reviews.findById(demianReview.getId()).orElseThrow().softDelete();
            reviews.findById(princeReview.getId()).orElseThrow().update("여우가 길들인다는 말을 설명하는 장면이 좋았다.", 5, littlePrince);
        });
        indexer.runOnce();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM review_chunks WHERE review_id = ?",
                Long.class, demianReview.getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT content FROM review_chunks WHERE review_id = ?",
                String.class, princeReview.getId())).contains("여우가 길들인다");

        AssistantAnswerResponse answer = assistant.ask(me.getId(), "데미안 알을 깨고 나오는 장면", AssistantScope.MINE);

        assertThat(answer.status()).isEqualTo(AssistantAnswerStatus.NO_RELEVANT_REVIEWS);
        verify(responsesClient, never()).generate(anyString(), anyString(), anyString(), anyMap(), anyInt());
    }

    @Test
    void deactivationDeletesIndexedCopiesRightAway() {
        User me = user();
        review(me, demian, "데미안을 읽고 알을 깨고 나오는 장면이 오래 남았다.");
        assistant.activate(me.getId());
        indexer.runOnce();
        assertThat(chunkCount(me)).isEqualTo(1);

        assistant.deactivate(me.getId());

        assertThat(chunkCount(me)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM review_index_states WHERE user_id = ?",
                Long.class, me.getId())).isZero();
        assertThat(errorOf(() -> assistant.ask(me.getId(), "데미안", AssistantScope.MINE))).isEqualTo(ErrorCode.READING_ASSISTANT_NOT_ACTIVATED);
    }

    @Test
    void withdrawnUsersIndexIsRemoved() {
        User me = user();
        review(me, demian, "데미안을 읽고 알을 깨고 나오는 장면이 오래 남았다.");
        assistant.activate(me.getId());
        indexer.runOnce();

        tx.executeWithoutResult(status -> users.findById(me.getId()).orElseThrow().anonymizeForDeletion("탈퇴" + me.getId()));
        indexer.runOnce();

        assertThat(chunkCount(me)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM reading_assistant_users WHERE user_id = ?",
                Long.class, me.getId())).isZero();
    }

    @Test
    void doesNotReturnAnswerWithoutValidCitation() {
        User me = user();
        review(me, demian, "데미안을 읽고 알을 깨고 나오는 장면이 오래 남았다.");
        assistant.activate(me.getId());
        indexer.runOnce();
        answerWith("{\"answer\":\"주인공은 결국 성공합니다 [7]\",\"answerable\":true,\"citedSources\":[7]}");

        AssistantAnswerResponse answer = assistant.ask(me.getId(), "데미안 알을 깨고 나오는 장면 결말", AssistantScope.MINE);

        assertThat(answer.status()).isEqualTo(AssistantAnswerStatus.NO_ANSWER);
        assertThat(answer.answer()).isEqualTo(ReadingAssistantService.UNGROUNDED_MESSAGE);
        assertThat(answer.sources()).noneMatch(AssistantAnswerResponse.Source::cited);
    }

    @Test
    void failuresAreRecordedRetriedAndNotCountedAgainstDailyLimit() {
        User me = user();
        Review failing = review(me, demian, "데미안을 읽고 알을 깨고 나오는 장면이 오래 남았다.");
        assistant.activate(me.getId());
        doThrow(new AiCallException(Reason.TIMEOUT, "slow")).when(embeddingClient).embed(anyList());

        indexer.runOnce();

        assertThat(jdbc.queryForObject("SELECT status FROM review_index_states WHERE review_id = ?",
                String.class, failing.getId())).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT failure_count FROM review_index_states WHERE review_id = ?",
                Integer.class, failing.getId())).isEqualTo(1);

        // 한 편이라도 색인돼야 질문할 수 있으므로 성공시킨 뒤 질문 단계 실패를 본다
        jdbc.update("UPDATE review_index_states SET updated_at = now() - interval '1 day' WHERE review_id = ?", failing.getId());
        doAnswer(call -> FakeEmbedding.result(call.getArgument(0))).when(embeddingClient).embed(anyList());
        indexer.runOnce();
        assertThat(jdbc.queryForObject("SELECT status FROM review_index_states WHERE review_id = ?",
                String.class, failing.getId())).isEqualTo("INDEXED");

        doThrow(new AiCallException(Reason.TIMEOUT, "slow"))
                .when(embeddingClient).embed(eq(List.of("데미안 알을 깨는 장면")));
        assertThat(errorOf(() -> assistant.ask(me.getId(), "데미안 알을 깨는 장면", AssistantScope.MINE)))
                .isEqualTo(ErrorCode.READING_ASSISTANT_TIMEOUT);
        assertThat(jdbc.queryForObject(
                "SELECT error_type FROM reading_assistant_queries WHERE user_id = ? AND status = 'FAILED'",
                String.class, me.getId())).isEqualTo("TIMEOUT");
        assertThat(assistant.status(me.getId()).usedToday()).isZero();
    }

    @Test
    void stopsAtDailyLimit() {
        User me = user();
        review(me, demian, "데미안을 읽고 알을 깨고 나오는 장면이 오래 남았다.");
        assistant.activate(me.getId());
        indexer.runOnce();

        for (int i = 0; i < 3; i++) assistant.ask(me.getId(), "데미안 알을 깨는 장면 " + i, AssistantScope.MINE);

        assertThat(errorOf(() -> assistant.ask(me.getId(), "데미안 한 번 더", AssistantScope.MINE)))
                .isEqualTo(ErrorCode.READING_ASSISTANT_LIMIT_EXCEEDED);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM reading_assistant_queries WHERE user_id = ? AND input_tokens > 0",
                Long.class, me.getId())).isEqualTo(3);
    }

    @Test
    void apiRequiresLoginAndUsesLoggedInUser() throws Exception {
        mvc.perform(post("/api/reading-assistant/questions")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"데미안\"}"))
                .andExpect(status().isUnauthorized());

        User me = user();
        mvc.perform(get("/api/reading-assistant/status")
                        .with(authentication(new UsernamePasswordAuthenticationToken(me.getId(), null, List.of()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.available").value(true))
                .andExpect(jsonPath("$.data.activated").value(false));
    }

    private void answerWith(String json) {
        when(responsesClient.generate(anyString(), anyString(), anyString(), anyMap(), anyInt()))
                .thenReturn(new LlmResult(json, "fake-chat", 120, 30, 5));
    }

    private User user() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return users.save(User.create("ra-" + suffix + "@test.com", "도우미" + suffix, null));
    }

    private Review review(User author, Book book, String content) {
        return reviews.save(Review.builder().author(author).book(book).content(content).rating(5).build());
    }

    private long chunkCount(User user) {
        return jdbc.queryForObject("SELECT count(*) FROM review_chunks WHERE user_id = ?", Long.class, user.getId());
    }

    private ErrorCode errorOf(Runnable call) {
        Throwable error = catchThrowable(call::run);
        assertThat(error).isInstanceOf(CustomException.class);
        return ((CustomException) error).getErrorCode();
    }
}
