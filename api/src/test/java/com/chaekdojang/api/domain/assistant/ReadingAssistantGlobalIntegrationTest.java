package com.chaekdojang.api.domain.assistant;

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
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 공개 독후감 전체 검색(scope=ALL)을 운영과 같은 PostgreSQL 17 + pgvector 에서 검증한다.
 * 핵심은 "공개가 아닌 글은 어떤 경로로도 다른 사람의 답변에 나오지 않는다"이다. OpenAI 호출만 가짜로 바꾼다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class ReadingAssistantGlobalIntegrationTest {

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
        registry.add("app.reading-assistant.global-enabled", () -> "true");
        registry.add("app.reading-assistant.scheduler-enabled", () -> "false");
        registry.add("app.reading-assistant.index-batch-size", () -> "500");
        registry.add("app.reading-assistant.min-similarity", () -> "0.05");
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

    @BeforeEach
    void setUp() {
        reset(embeddingClient, responsesClient);
        when(embeddingClient.embed(anyList())).thenAnswer(call -> FakeEmbedding.result(call.getArgument(0)));
        when(responsesClient.generate(anyString(), anyString(), anyString(), anyMap(), anyInt()))
                .thenReturn(new LlmResult(
                        "{\"answer\":\"어떤 독자는 알을 깨는 장면을 꼽았어요 [1]\",\"answerable\":true,\"citedSources\":[1]}",
                        "fake-chat", 120, 30, 5));
        demian = books.save(Book.builder().title("데미안").author("헤르만 헤세").source(BookSource.KAKAO).build());
    }

    @Test
    void globalSearchUsesOnlyPublicReviewsOfOthers() {
        String tag = tag();
        User asker = user();
        User writer = user();
        User hiddenWriter = user();
        User spoilerWriter = user();
        User optedOut = user();
        User withdrawn = user();
        Review open = review(writer, "데미안 알을 깨는 장면 " + tag + " 공개문장");
        Review hidden = review(hiddenWriter, "데미안 알을 깨는 장면 " + tag + " 비공개문장");
        Review spoiler = reviews.save(Review.builder().author(spoilerWriter).book(demian)
                .content("데미안 알을 깨는 장면 " + tag + " 결말스포문장").rating(5).spoiler(true).build());
        Review optedOutReview = review(optedOut, "데미안 알을 깨는 장면 " + tag + " 제외문장");
        Review withdrawnReview = review(withdrawn, "데미안 알을 깨는 장면 " + tag + " 탈퇴문장");
        tx.executeWithoutResult(status -> reviews.findById(hidden.getId()).orElseThrow().hide());
        assistant.setAiSearchOptOut(optedOut.getId(), true);
        tx.executeWithoutResult(status ->
                users.findById(withdrawn.getId()).orElseThrow().anonymizeForDeletion("탈퇴" + withdrawn.getId()));
        assistant.acknowledgeNotice(asker.getId());

        indexer.runOnce();

        assertThat(chunkCountOfReview(open)).isEqualTo(1);
        assertThat(chunkCountOfReview(hidden)).isZero();
        assertThat(chunkCountOfReview(spoiler)).isZero();
        assertThat(chunkCountOfReview(optedOutReview)).isZero();
        assertThat(chunkCountOfReview(withdrawnReview)).isZero();

        AssistantAnswerResponse answer = assistant.ask(asker.getId(), "데미안 알을 깨는 장면 " + tag, AssistantScope.ALL);

        assertThat(answer.status()).isEqualTo(AssistantAnswerStatus.ANSWERED);
        List<Long> sourceIds = answer.sources().stream().map(AssistantAnswerResponse.Source::reviewId).toList();
        assertThat(sourceIds).contains(open.getId())
                .doesNotContain(hidden.getId(), spoiler.getId(), optedOutReview.getId(), withdrawnReview.getId());
        AssistantAnswerResponse.Source top = answer.sources().get(0);
        assertThat(top.reviewId()).isEqualTo(open.getId());
        assertThat(top.authorNickname()).isEqualTo(writer.getNickname());
        assertThat(top.mine()).isFalse();

        ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(responsesClient).generate(system.capture(), prompt.capture(), anyString(), anyMap(), anyInt());
        assertThat(system.getValue()).isEqualTo(AssistantPrompt.GLOBAL_SYSTEM);
        assertThat(prompt.getValue()).contains("공개문장")
                .doesNotContain("비공개문장", "결말스포문장", "제외문장", "탈퇴문장", writer.getNickname());
        assertThat(jdbc.queryForObject(
                "SELECT scope FROM reading_assistant_queries WHERE user_id = ? ORDER BY id DESC LIMIT 1",
                String.class, asker.getId())).isEqualTo("ALL");
    }

    @Test
    void reviewMadePrivateDisappearsFromNextQuestionBeforeCleanup() {
        String tag = tag();
        User asker = user();
        User writer = user();
        Review review = review(writer, "데미안 알을 깨는 장면 " + tag + " 곧숨길문장");
        assistant.acknowledgeNotice(asker.getId());
        indexer.runOnce();
        assertThat(chunkCountOfReview(review)).isEqualTo(1);

        tx.executeWithoutResult(status -> reviews.findById(review.getId()).orElseThrow().hide());

        AssistantAnswerResponse answer = assistant.ask(asker.getId(), "데미안 알을 깨는 장면 " + tag, AssistantScope.ALL);
        assertThat(answer.sources()).extracting(AssistantAnswerResponse.Source::reviewId).doesNotContain(review.getId());

        indexer.runOnce();
        assertThat(chunkCountOfReview(review)).isZero();
    }

    @Test
    void optOutRemovesFromOthersSearchAndOptInComesBack() {
        String tag = tag();
        User asker = user();
        User writer = user();
        Review review = review(writer, "데미안 알을 깨는 장면 " + tag + " 왔다갔다문장");
        assistant.acknowledgeNotice(asker.getId());
        indexer.runOnce();

        assistant.setAiSearchOptOut(writer.getId(), true);

        assertThat(chunkCountOfReview(review)).isZero();
        assertThat(assistant.status(writer.getId()).aiSearchOptOut()).isTrue();
        assertThat(assistant.ask(asker.getId(), "데미안 알을 깨는 장면 " + tag, AssistantScope.ALL).sources())
                .extracting(AssistantAnswerResponse.Source::reviewId).doesNotContain(review.getId());

        assistant.setAiSearchOptOut(writer.getId(), false);
        indexer.runOnce();

        assertThat(chunkCountOfReview(review)).isEqualTo(1);
    }

    @Test
    void deactivatingMyAssistantKeepsMyPublicReviewsForOthers() {
        String tag = tag();
        User me = user();
        Review publicReview = review(me, "데미안 알을 깨는 장면 " + tag + " 공개");
        Review privateReview = review(me, "데미안 알을 깨는 장면 " + tag + " 비공개");
        tx.executeWithoutResult(status -> reviews.findById(privateReview.getId()).orElseThrow().hide());
        assistant.activate(me.getId());
        indexer.runOnce();
        assertThat(chunkCountOfReview(publicReview)).isEqualTo(1);
        assertThat(chunkCountOfReview(privateReview)).isEqualTo(1);

        assistant.deactivate(me.getId());

        assertThat(chunkCountOfReview(publicReview)).isEqualTo(1);
        assertThat(chunkCountOfReview(privateReview)).isZero();
    }

    @Test
    void mineScopeStillReturnsOnlyMyReviewsEvenWhenOthersAreIndexed() {
        String tag = tag();
        User me = user();
        User other = user();
        Review mine = review(me, "데미안 알을 깨는 장면 " + tag + " 내문장");
        review(other, "데미안 알을 깨는 장면 " + tag + " 남의문장");
        assistant.activate(me.getId());
        indexer.runOnce();

        AssistantAnswerResponse answer = assistant.ask(me.getId(), "데미안 알을 깨는 장면 " + tag, AssistantScope.MINE);

        assertThat(answer.sources()).extracting(AssistantAnswerResponse.Source::reviewId).containsOnly(mine.getId());
        assertThat(answer.sources().get(0).mine()).isTrue();
    }

    @Test
    void oneAuthorCannotFillAllSources() {
        String tag = tag();
        User asker = user();
        User prolific = user();
        User another = user();
        for (int i = 0; i < 5; i++) review(prolific, "데미안 알을 깨는 장면 " + tag + " 다작" + i);
        Review anotherReview = review(another, "데미안 알을 깨는 장면 " + tag + " 다른독자");
        assistant.acknowledgeNotice(asker.getId());
        indexer.runOnce();

        AssistantAnswerResponse answer = assistant.ask(asker.getId(), "데미안 알을 깨는 장면 " + tag, AssistantScope.ALL);

        assertThat(answer.sources().stream().filter(s -> s.authorNickname().equals(prolific.getNickname())).count())
                .isLessThanOrEqualTo(2);
        assertThat(answer.sources()).extracting(AssistantAnswerResponse.Source::reviewId).contains(anotherReview.getId());
        assertThat(answer.sources()).extracting(AssistantAnswerResponse.Source::reviewId).doesNotHaveDuplicates();
    }

    @Test
    void globalQuestionNeedsNoticeButNotActivation() {
        User asker = user();

        assertThat(errorOf(() -> assistant.ask(asker.getId(), "데미안", AssistantScope.ALL)))
                .isEqualTo(ErrorCode.READING_ASSISTANT_NOTICE_REQUIRED);

        assistant.acknowledgeNotice(asker.getId());
        assertThat(assistant.status(asker.getId()).noticeAcknowledged()).isTrue();
        assertThat(assistant.status(asker.getId()).activated()).isFalse();
    }

    @Test
    void apiDefaultsToMineScopeAndAcceptsAll() throws Exception {
        String tag = tag();
        User me = user();
        review(user(), "데미안 알을 깨는 장면 " + tag);
        indexer.runOnce();
        var auth = authentication(new UsernamePasswordAuthenticationToken(me.getId(), null, List.of()));

        // 범위를 보내지 않는 기존 화면은 내 독후감 검색 — 켜지 않았으니 거절된다
        mvc.perform(post("/api/reading-assistant/questions").with(auth)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"데미안\"}"))
                .andExpect(status().isConflict());

        mvc.perform(post("/api/reading-assistant/notice").with(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.noticeAcknowledged").value(true))
                .andExpect(jsonPath("$.data.globalAvailable").value(true));
        mvc.perform(post("/api/reading-assistant/questions").with(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"데미안 알을 깨는 장면 " + tag + "\",\"scope\":\"ALL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ANSWERED"));
        mvc.perform(put("/api/reading-assistant/ai-search").with(auth)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"optOut\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.aiSearchOptOut").value(true));
    }

    private String tag() {
        return "태그" + UUID.randomUUID().toString().substring(0, 6);
    }

    private User user() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return users.save(User.create("rag-" + suffix + "@test.com", "독자" + suffix, null));
    }

    private Review review(User author, String content) {
        return reviews.save(Review.builder().author(author).book(demian).content(content).rating(5).build());
    }

    private long chunkCountOfReview(Review review) {
        return jdbc.queryForObject("SELECT count(*) FROM review_chunks WHERE review_id = ?", Long.class, review.getId());
    }

    private ErrorCode errorOf(Runnable call) {
        Throwable error = catchThrowable(call::run);
        assertThat(error).isInstanceOf(CustomException.class);
        return ((CustomException) error).getErrorCode();
    }
}
