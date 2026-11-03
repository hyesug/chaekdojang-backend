package com.chaekdojang.api.domain.assistant;

import org.springframework.core.codec.CodecException;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.util.concurrent.TimeoutException;

/**
 * 외부 AI 호출 실패. 원인 종류(reason)로 재시도 여부와 오류 기록을 나눈다.
 * 메시지에는 키·요청 본문을 넣지 않는다.
 */
public class AiCallException extends RuntimeException {

    public enum Reason {
        NOT_CONFIGURED(false),
        TIMEOUT(true),
        NETWORK(true),
        RATE_LIMITED(true),
        SERVER_ERROR(true),
        CLIENT_ERROR(false),
        INVALID_RESPONSE(false),
        UNKNOWN(false);

        private final boolean retryable;

        Reason(boolean retryable) { this.retryable = retryable; }

        public boolean isRetryable() { return retryable; }
    }

    private final Reason reason;

    public AiCallException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public AiCallException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason getReason() { return reason; }

    public boolean isRetryable() { return reason.isRetryable(); }

    /**
     * WebClient 호출에서 난 예외를 원인 종류로 바꾼다.
     * 응답 크기 초과·JSON 해석 실패는 WebClient 가 HTTP 200 짜리 WebClientResponseException 으로 감쌀 수 있어
     * 원인(cause)부터 확인한다.
     */
    static AiCallException from(Throwable error) {
        if (error instanceof AiCallException e) return e;
        if (hasCause(error, TimeoutException.class)) {
            return new AiCallException(Reason.TIMEOUT, "AI API did not respond in time.", error);
        }
        if (hasCause(error, DataBufferLimitException.class)) {
            return new AiCallException(Reason.INVALID_RESPONSE, "AI API response exceeded the size limit.", error);
        }
        if (hasCause(error, CodecException.class)) {
            return new AiCallException(Reason.INVALID_RESPONSE, "AI API response could not be decoded.", error);
        }
        if (error instanceof WebClientResponseException e) {
            int status = e.getStatusCode().value();
            Reason reason = status == 429 ? Reason.RATE_LIMITED
                    : status >= 500 ? Reason.SERVER_ERROR
                    : status >= 400 ? Reason.CLIENT_ERROR
                    : Reason.INVALID_RESPONSE;
            return new AiCallException(reason, "AI API responded with HTTP " + status + ".", e);
        }
        if (error instanceof WebClientRequestException) {
            return new AiCallException(Reason.NETWORK, "AI API could not be reached.", error);
        }
        return new AiCallException(Reason.UNKNOWN, "AI API call failed: " + error.getClass().getSimpleName(), error);
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < 10; depth++) {
            if (type.isInstance(current)) return true;
            current = current.getCause();
        }
        return false;
    }
}
