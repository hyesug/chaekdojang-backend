package com.chaekdojang.api.domain.admin;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 관리자 방문 집계의 유입 경로 이름. 검색 엔진과 AI 답변 서비스에서 온 방문을 따로 셀 수 있게 묶는다.
 * Gemini 는 google 주소라 "구글"보다 먼저 본다.
 * http(s) 주소는 호스트만 보고 판단해 경로에 "google" 같은 글자가 있어도 잘못 묶이지 않게 한다.
 * 리퍼러가 없으면 "직접 방문"으로 센다. AI 서비스 앱이나 일부 화면은 리퍼러를 보내지 않아
 * 실제 AI 유입도 여기에 섞일 수 있다.
 */
public final class ReferrerLabels {

    private static final String DIRECT = "직접 방문";

    /** 순서가 곧 우선순위다. 호스트가 도메인과 같거나 그 하위 도메인이면 맞는다. */
    private static final List<Rule> DOMAIN_RULES = List.of(
            new Rule("ChatGPT", "chatgpt.com", "chat.openai.com"),
            new Rule("Perplexity", "perplexity.ai"),
            new Rule("Claude", "claude.ai"),
            new Rule("Gemini", "gemini.google.com", "bard.google.com"),
            new Rule("Copilot", "copilot.microsoft.com", "copilot.cloud.microsoft")
    );

    private ReferrerLabels() {
    }

    public static String of(String referrer) {
        if (referrer == null || referrer.isBlank()) return DIRECT;
        if (referrer.equals("chaekdojang://invite/kakao-reading-group")) return "카카오 독서모임 초대 유입";
        if (referrer.equals("chaekdojang://invite/reading-group-link")) return "독서모임 초대 링크 유입";
        String host = httpHost(referrer.trim());
        String label = host != null ? byHost(host) : bySubstring(referrer.toLowerCase(Locale.ROOT));
        return label != null ? label : referrer;
    }

    private static String byHost(String host) {
        if (hasLabel(host, "brunch")) return "브런치";
        for (Rule rule : DOMAIN_RULES) {
            if (rule.matches(host)) return rule.label();
        }
        if (hasLabel(host, "google")) return "구글";
        if (isDomain(host, "bing.com")) return "빙";
        if (hasLabel(host, "naver")) return "네이버";
        if (isDomain(host, "daum.net")) return "다음";
        if (hasLabel(host, "instagram")) return "인스타그램";
        if (host.contains("chaekdojang")) return "책도장 내부";
        return null;
    }

    /** 앱 리퍼러(android-app:// 등)처럼 호스트를 뽑을 수 없는 값은 글자 포함 여부로 본다. */
    private static String bySubstring(String value) {
        if (value.contains("brunch")) return "브런치";
        for (Rule rule : DOMAIN_RULES) {
            if (rule.domains().stream().anyMatch(value::contains)) return rule.label();
        }
        if (value.contains("google")) return "구글";
        if (value.contains("bing.com")) return "빙";
        if (value.contains("naver")) return "네이버";
        if (value.contains("daum.net")) return "다음";
        if (value.contains("instagram")) return "인스타그램";
        if (value.contains("chaekdojang")) return "책도장 내부";
        return null;
    }

    private static String httpHost(String referrer) {
        try {
            URI uri = new URI(referrer);
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return null;
            String host = uri.getHost();
            return host == null || host.isBlank() ? null : host.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isDomain(String host, String domain) {
        return host.equals(domain) || host.endsWith("." + domain);
    }

    /** google.co.kr, search.naver.com 처럼 점으로 나눈 한 칸이 이름과 같으면 맞는다. */
    private static boolean hasLabel(String host, String name) {
        return Arrays.asList(host.split("\\.")).contains(name);
    }

    private record Rule(String label, List<String> domains) {
        Rule(String label, String... domains) {
            this(label, List.of(domains));
        }

        boolean matches(String host) {
            return domains.stream().anyMatch(domain -> isDomain(host, domain));
        }
    }
}
