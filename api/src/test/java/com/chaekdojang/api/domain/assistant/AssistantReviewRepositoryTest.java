package com.chaekdojang.api.domain.assistant;

import com.chaekdojang.api.domain.book.Book;
import com.chaekdojang.api.domain.book.BookRepository;
import com.chaekdojang.api.domain.book.BookSource;
import com.chaekdojang.api.domain.review.Review;
import com.chaekdojang.api.domain.review.ReviewRepository;
import com.chaekdojang.api.domain.user.User;
import com.chaekdojang.api.domain.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** 사용자 격리: 도우미는 로그인 사용자가 쓴, 삭제되지 않은 독후감만 읽어야 한다. */
@DataJpaTest
@ActiveProfiles("test")
class AssistantReviewRepositoryTest {

    @Autowired AssistantReviewRepository assistantReviews;
    @Autowired UserRepository users;
    @Autowired BookRepository books;
    @Autowired ReviewRepository reviews;

    private User me;
    private Review mine;
    private Review myHidden;
    private Review myWithoutBook;
    private Review myDeleted;
    private Review othersReview;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        me = users.save(User.create("me-" + suffix + "@test.com", "나" + suffix, null));
        User other = users.save(User.create("other-" + suffix + "@test.com", "남" + suffix, null));
        Book book = books.save(Book.builder().title("데미안").author("헤르만 헤세").source(BookSource.KAKAO).build());

        mine = reviews.save(review(book, me, "알을 깨고 나오는 장면이 오래 남았다."));
        myHidden = reviews.save(review(book, me, "나만 보려고 쓴 솔직한 감상."));
        myHidden.hide();
        myWithoutBook = reviews.save(review(null, me, "책을 연결하지 않은 메모."));
        myDeleted = reviews.save(review(book, me, "지운 독후감."));
        myDeleted.softDelete();
        othersReview = reviews.save(review(book, other, "다른 사람의 데미안 독후감."));
        reviews.flush();
    }

    @Test
    void listsOnlyMyUndeletedReviewsIncludingPrivateOnes() {
        // 나만 보기 글은 공개 조회에는 안 나온다 — 그래도 본인 도우미에는 나와야 한다
        assertThat(reviews.findByIdAndDeletedAtIsNullAndHiddenFalse(myHidden.getId())).isEmpty();

        assertThat(assistantReviews.findAllSourcesByUser(me.getId()))
                .extracting(ReviewSource::reviewId)
                .containsExactlyInAnyOrder(mine.getId(), myHidden.getId(), myWithoutBook.getId())
                .doesNotContain(myDeleted.getId(), othersReview.getId());
    }

    @Test
    void includesBookInfoAndKeepsReviewsWithoutBook() {
        ReviewSource withBook = assistantReviews.findSourceByUserAndReview(me.getId(), mine.getId()).orElseThrow();
        assertThat(withBook.bookTitle()).isEqualTo("데미안");
        assertThat(withBook.bookAuthor()).isEqualTo("헤르만 헤세");
        assertThat(withBook.content()).isEqualTo("알을 깨고 나오는 장면이 오래 남았다.");
        assertThat(withBook.createdAt()).isNotNull();

        ReviewSource withoutBook = assistantReviews.findSourceByUserAndReview(me.getId(), myWithoutBook.getId()).orElseThrow();
        assertThat(withoutBook.bookTitle()).isNull();
        assertThat(withoutBook.bookAuthor()).isNull();
    }

    @Test
    void cannotReadSomeoneElsesOrDeletedReviewById() {
        assertThat(assistantReviews.findSourceByUserAndReview(me.getId(), othersReview.getId())).isEmpty();
        assertThat(assistantReviews.findSourceByUserAndReview(me.getId(), myDeleted.getId())).isEmpty();
        assertThat(assistantReviews.findSourceByUserAndReview(me.getId(), myHidden.getId())).isPresent();
    }

    @Test
    void returnsNothingWithoutUserId() {
        assertThat(assistantReviews.findAllSourcesByUser(null)).isEmpty();
        assertThat(assistantReviews.findSourceByUserAndReview(null, mine.getId())).isEmpty();
    }

    private Review review(Book book, User author, String content) {
        return Review.builder().book(book).author(author).content(content).rating(5).build();
    }
}
