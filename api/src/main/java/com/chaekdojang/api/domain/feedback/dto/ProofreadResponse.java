package com.chaekdojang.api.domain.feedback.dto;

import java.util.List;

public record ProofreadResponse(
        List<ProofreadCorrection> corrections
) {
}
