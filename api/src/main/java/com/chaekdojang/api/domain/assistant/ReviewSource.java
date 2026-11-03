package com.chaekdojang.api.domain.assistant;

import java.time.LocalDateTime;

/** 도우미가 색인·인용하는 독후감 한 편. 책이 연결되지 않은 독후감은 bookTitle·bookAuthor 가 null 이다. */
public record ReviewSource(
        Long reviewId,
        String bookTitle,
        String bookAuthor,
        String content,
        LocalDateTime createdAt
) {}
