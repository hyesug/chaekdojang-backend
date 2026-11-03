package com.chaekdojang.api.domain.assistant;

import com.chaekdojang.api.domain.assistant.AiCallException.Reason;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 모델 답변(JSON)을 읽고 근거 번호를 검증한다. 검색 결과 범위(1..sourceCount) 밖의 번호는 버리고,
 * 본문에 [n] 으로 표시했지만 citedSources 에 빠진 번호는 합친다.
 */
final class AssistantAnswerParser {

    private static final Pattern CITATION = Pattern.compile("\\[(\\d{1,3})]");

    record Parsed(String answer, boolean answerable, List<Integer> citedSources) {}

    private AssistantAnswerParser() {}

    static Parsed parse(ObjectMapper objectMapper, String json, int sourceCount) {
        JsonNode node;
        try {
            node = objectMapper.readTree(json);
        } catch (Exception e) {
            throw new AiCallException(Reason.INVALID_RESPONSE, "Assistant answer is not valid JSON.", e);
        }
        String answer = node.path("answer").asText("").strip();
        if (answer.isEmpty()) throw new AiCallException(Reason.INVALID_RESPONSE, "Assistant answer is blank.");

        Set<Integer> cited = new LinkedHashSet<>();
        for (JsonNode number : node.path("citedSources")) {
            if (number.canConvertToInt() && inRange(number.asInt(), sourceCount)) cited.add(number.asInt());
        }
        Matcher matcher = CITATION.matcher(answer);
        while (matcher.find()) {
            int number = Integer.parseInt(matcher.group(1));
            if (inRange(number, sourceCount)) cited.add(number);
        }
        String cleaned = CITATION.matcher(answer).replaceAll(match ->
                inRange(Integer.parseInt(match.group(1)), sourceCount) ? Matcher.quoteReplacement(match.group()) : "");
        return new Parsed(cleaned.strip(), node.path("answerable").asBoolean(false), List.copyOf(cited));
    }

    private static boolean inRange(int number, int sourceCount) {
        return number >= 1 && number <= sourceCount;
    }
}
