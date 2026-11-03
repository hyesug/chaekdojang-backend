package com.chaekdojang.api.domain.assistant;

import com.chaekdojang.api.domain.review.Review;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * 도우미가 읽는 독후감. JpaRepository 가 아닌 Repository 를 상속해 findAll·findById 같은 기본 메서드를
 * 만들지 않는다 — 사용자 id 없이 부를 수 있는 조회가 아예 없다.
 * 본인이 쓴 것 중 삭제되지 않은 것만 돌려주고, 나만 보기·예약 공개 글은 본인 글이라 포함한다.
 */
public interface AssistantReviewRepository extends Repository<Review, Long> {

    @Query("""
            SELECT new com.chaekdojang.api.domain.assistant.ReviewSource(
                r.id, b.title, b.author, r.content, r.createdAt)
            FROM Review r LEFT JOIN r.book b
            WHERE r.author.id = :userId AND r.deletedAt IS NULL
            ORDER BY r.createdAt DESC, r.id DESC
            """)
    List<ReviewSource> findAllSourcesByUser(@Param("userId") Long userId);

    @Query("""
            SELECT new com.chaekdojang.api.domain.assistant.ReviewSource(
                r.id, b.title, b.author, r.content, r.createdAt)
            FROM Review r LEFT JOIN r.book b
            WHERE r.author.id = :userId AND r.id = :reviewId AND r.deletedAt IS NULL
            """)
    Optional<ReviewSource> findSourceByUserAndReview(
            @Param("userId") Long userId, @Param("reviewId") Long reviewId);
}
