package com.chaekdojang.api.domain.feedback;

import com.chaekdojang.api.domain.feedback.dto.ProofreadCorrection;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ProofreadCorrectionFilterTest {

    private static final String CONTENT = "책을 읽고 나서 생각이 바꼈다. 그래서 공부 해보고 싶다. 공부 해보고 싶다는 마음이 컸다.";

    @Test
    void 원문에_정확히_한_번_나오고_실제로_달라진_교정만_남긴다() {
        List<ProofreadCorrection> result = FeedbackService.applicableCorrections(CONTENT, List.of(
                new ProofreadCorrection("생각이 바꼈다", "생각이 바뀌었다", "맞춤법"),
                // 원문에 없는 구간 — 모델이 잘못 옮겼다
                new ProofreadCorrection("생각이 바꼇다", "생각이 바뀌었다", "맞춤법"),
                // 원문에 두 번 나온다 — 어느 쪽인지 알 수 없다
                new ProofreadCorrection("공부 해보고 싶다", "공부해 보고 싶다", "띄어쓰기"),
                // 바뀐 것이 없다
                new ProofreadCorrection("책을 읽고", "책을 읽고", "띄어쓰기"),
                // 같은 구간을 두 번 냈다
                new ProofreadCorrection("생각이 바꼈다", "생각이 바뀌었다", "맞춤법")
        ));

        assertThat(result).containsExactly(new ProofreadCorrection("생각이 바꼈다", "생각이 바뀌었다", "맞춤법"));
    }

    @Test
    void 비어_있거나_null_인_항목은_건너뛴다() {
        assertThat(FeedbackService.applicableCorrections(CONTENT, null)).isEmpty();
        assertThat(FeedbackService.applicableCorrections(CONTENT, Arrays.asList(
                null,
                new ProofreadCorrection("", "x", "맞춤법"),
                new ProofreadCorrection(null, "x", "맞춤법"),
                new ProofreadCorrection("그래서", null, "맞춤법")
        ))).isEmpty();
    }
}
