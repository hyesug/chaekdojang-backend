package com.chaekdojang.api.domain.feedback.dto;

public record ProofreadCorrection(
        String before,
        String after,
        String kind
) {
}
