package com.chaekdojang.api.domain.assistant;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 독후감을 검색 단위(청크)로 나눈다.
 * chunk-max-chars 이하면 한 덩어리로 두고, 더 긴 글은 줄 → 문장 → 글자 순으로 경계를 찾아 나눈다.
 * 덩어리 수를 ceil(길이 / 최대) 로 정하고 그만큼 고르게 나눠, 마지막 조각만 아주 짧아지는 일을 줄인다.
 * 공백·줄바꿈만 정리하고 원문 글자는 버리지 않는다.
 */
@Component
@RequiredArgsConstructor
public class ReviewChunker {

    private static final int MIN_CHUNK_CHARS = 100;
    // 마침표·물음표·느낌표·말줄임표(뒤에 닫는 따옴표·괄호가 올 수 있음) 다음의 공백에서 문장을 나눈다
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?…][\"'”’」』)]?)\\s+");

    private final ReadingAssistantProperties properties;

    public List<String> chunk(String content) {
        String text = normalize(content);
        if (text.isEmpty()) return List.of();
        int max = Math.max(MIN_CHUNK_CHARS, properties.getChunkMaxChars());
        if (text.length() <= max) return List.of(text);

        int count = (int) Math.ceil((double) text.length() / max);
        int target = (int) Math.ceil((double) text.length() / count);
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String line : text.split("\n")) {
            String separator = "\n";
            for (String piece : pieces(line, target)) {
                if (!current.isEmpty() && current.length() + separator.length() + piece.length() > target) {
                    chunks.add(current.toString());
                    current.setLength(0);
                }
                if (!current.isEmpty()) current.append(separator);
                current.append(piece);
                separator = " ";
            }
        }
        if (!current.isEmpty()) chunks.add(current.toString());
        return List.copyOf(chunks);
    }

    private String normalize(String content) {
        if (content == null) return "";
        return content.replace("\r\n", "\n").replace('\r', '\n')
                .lines()
                .map(String::strip)
                .filter(line -> !line.isEmpty())
                .collect(Collectors.joining("\n"));
    }

    /** 한 줄을 limit 이하 조각으로 — 문장 경계를 먼저 쓰고, 문장도 길면 글자 수로 자른다. */
    private List<String> pieces(String line, int limit) {
        if (line.length() <= limit) return List.of(line);
        List<String> pieces = new ArrayList<>();
        for (String sentence : SENTENCE_END.split(line)) {
            if (sentence.length() <= limit) pieces.add(sentence);
            else hardCut(sentence, limit, pieces);
        }
        return pieces;
    }

    private void hardCut(String sentence, int limit, List<String> out) {
        int start = 0;
        while (sentence.length() - start > limit) {
            int end = start + limit;
            int space = sentence.lastIndexOf(' ', end);
            if (space > start + limit / 2) {
                end = space; // 단어 중간을 피한다
            } else if (Character.isHighSurrogate(sentence.charAt(end - 1))) {
                end--; // 이모지 같은 두 칸짜리 글자를 반으로 가르지 않는다
            }
            out.add(sentence.substring(start, end).strip());
            start = end;
            while (start < sentence.length() && sentence.charAt(start) == ' ') start++;
        }
        if (start < sentence.length()) out.add(sentence.substring(start).strip());
    }
}
