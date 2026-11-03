package com.chaekdojang.api.domain.assistant;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewChunkerTest {

    private static final int MAX = 300;

    @Test
    void returnsNothingForBlankContent() {
        assertThat(chunker(MAX).chunk(null)).isEmpty();
        assertThat(chunker(MAX).chunk(" \r\n\t ")).isEmpty();
    }

    @Test
    void keepsShortReviewAsOneChunkWithTidiedLines() {
        List<String> chunks = chunker(MAX).chunk("  첫 줄입니다.  \r\n\r\n\r\n둘째 줄입니다.\r\n");

        assertThat(chunks).containsExactly("첫 줄입니다.\n둘째 줄입니다.");
    }

    @Test
    void splitsLongReviewAtLineBoundariesIntoEvenChunks() {
        // 120자 줄 6개(약 725자) → 최대 300자면 3덩어리, 각 덩어리는 고르게 약 242자 이하
        String line = "가".repeat(119) + ".";
        String content = String.join("\n", line, line, line, line, line, line);

        List<String> chunks = chunker(MAX).chunk(content);

        assertThat(chunks).hasSize(3);
        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.length()).isLessThanOrEqualTo(MAX));
        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk).doesNotStartWith("\n").doesNotEndWith("\n"));
        assertKeepsAllText(content, chunks);
    }

    @Test
    void splitsLongLineAtSentenceEnds() {
        String sentence = "이 책은 오래 남는다. ";
        String content = sentence.repeat(60).strip(); // 줄바꿈 없이 약 700자

        List<String> chunks = chunker(MAX).chunk(content);

        assertThat(chunks.size()).isGreaterThan(1);
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.length()).isLessThanOrEqualTo(MAX);
            assertThat(chunk).endsWith("다.");
        });
        assertKeepsAllText(content, chunks);
    }

    @Test
    void cutsTextWithoutPunctuationOrSpacesByLength() {
        String content = "나".repeat(1_000);

        List<String> chunks = chunker(MAX).chunk(content);

        assertThat(chunks).hasSize(4);
        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.length()).isLessThanOrEqualTo(MAX));
        assertKeepsAllText(content, chunks);
    }

    @Test
    void neverSplitsEmojiInHalf() {
        // 이모지는 UTF-16 두 칸이라 홀수 위치에서 자르면 깨진 글자가 생긴다
        String content = "가" + "😀".repeat(400);

        List<String> chunks = chunker(MAX).chunk(content);

        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(Character.isLowSurrogate(chunk.charAt(0))).isFalse();
            assertThat(Character.isHighSurrogate(chunk.charAt(chunk.length() - 1))).isFalse();
        });
        assertKeepsAllText(content, chunks);
    }

    @Test
    void longestRealReviewBecomesTwoChunksWithDefaultLimit() {
        // 운영 독후감 최대 길이(약 2,600자)를 기본값 1,500자로 나누면 두 덩어리
        String paragraph = "문장 하나가 오래 마음에 남았다. ".repeat(10).strip();
        String content = String.join("\n", Collections.nCopies(14, paragraph));

        List<String> chunks = chunker(1_500).chunk(content);

        assertThat(content.length()).isBetween(2_400, 2_800);
        assertThat(chunks).hasSize(2);
        assertKeepsAllText(content, chunks);
    }

    private ReviewChunker chunker(int maxChars) {
        ReadingAssistantProperties properties = new ReadingAssistantProperties();
        properties.setChunkMaxChars(maxChars);
        return new ReviewChunker(properties);
    }

    private void assertKeepsAllText(String original, List<String> chunks) {
        assertThat(String.join("", chunks).replaceAll("\\s", ""))
                .isEqualTo(original.replaceAll("\\s", ""));
    }
}
