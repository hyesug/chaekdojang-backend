package com.chaekdojang.api.domain.assistant.dto;

import jakarta.validation.constraints.NotNull;

/** 내 공개 독후감을 다른 사람의 AI 도우미 검색에서 뺄지(true) 넣을지(false). */
public record AiSearchOptOutRequest(@NotNull Boolean optOut) {}
