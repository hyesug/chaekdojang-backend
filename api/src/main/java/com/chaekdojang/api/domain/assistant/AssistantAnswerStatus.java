package com.chaekdojang.api.domain.assistant;

import java.util.EnumSet;
import java.util.Set;

/** 질문 한 번의 결과. 답을 돌려준 경우만 하루 한도에 센다 — 외부 AI 장애(FAILED)로 사용자 횟수를 깎지 않는다. */
public enum AssistantAnswerStatus {
    /** 근거 독후감을 인용한 답변 */
    ANSWERED,
    /** 관련 독후감은 찾았지만 그 내용으로는 답할 수 없음(근거 없는 답변을 막은 경우 포함) */
    NO_ANSWER,
    /** 질문과 충분히 가까운 독후감이 없음 — 답변 모델은 부르지 않음 */
    NO_RELEVANT_REVIEWS,
    /** 쓴 독후감이 없음 */
    NO_REVIEWS,
    /** 독후감 정리(색인) 중 */
    INDEXING,
    /** 외부 AI 호출 실패 */
    FAILED;

    public static final Set<AssistantAnswerStatus> COUNTED =
            EnumSet.of(ANSWERED, NO_ANSWER, NO_RELEVANT_REVIEWS);
}
