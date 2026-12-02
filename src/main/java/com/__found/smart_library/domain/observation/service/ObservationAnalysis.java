package com.__found.smart_library.domain.observation.service;

import com.__found.smart_library.domain.book.repository.BookMatchInfo;
import com.__found.smart_library.domain.observation.entity.ObservationAnalysisStatus;
import com.__found.smart_library.domain.observation.entity.ObservationStatusReason;
import com.__found.smart_library.domain.observation.service.MatchResult.Candidate;
import java.math.BigDecimal;
import java.util.List;

/**
 * 관측 1건의 자동 분석 결과(저장 전 계산 결과).
 *
 * @param reason     NORMAL 이면 null
 * @param parsed     파싱에 성공했을 때만 값이 있다(OCR_FAILED 이면 null)
 * @param matchedBook 자동으로 식별한 도서. 식별 후 판정이 바뀌어도 유지한다.
 * @param confidence 식별한 도서의 매칭 신뢰도
 * @param candidates NO_MATCH·AMBIGUOUS_MATCH 일 때의 후보(0~3건), 그 외에는 빈 목록
 */
public record ObservationAnalysis(
        ObservationAnalysisStatus status,
        ObservationStatusReason reason,
        ParsedCallNumber parsed,
        BookMatchInfo matchedBook,
        BigDecimal confidence,
        List<Candidate> candidates
) {

    static ObservationAnalysis ocrFailed() {
        return new ObservationAnalysis(ObservationAnalysisStatus.REVIEW_REQUIRED, ObservationStatusReason.OCR_FAILED,
                null, null, null, List.of());
    }

    static ObservationAnalysis unresolved(ObservationStatusReason reason, ParsedCallNumber parsed,
                                          List<Candidate> candidates) {
        return new ObservationAnalysis(ObservationAnalysisStatus.REVIEW_REQUIRED, reason, parsed, null, null,
                candidates);
    }

    /** 도서가 식별된 경우의 판정 결과. 식별 정보(도서·신뢰도)는 어떤 상태든 유지한다. */
    static ObservationAnalysis identified(ObservationAnalysisStatus status, ObservationStatusReason reason,
                                          ParsedCallNumber parsed, MatchResult match) {
        return new ObservationAnalysis(status, reason, parsed, match.matchedBook(), match.confidence(),
                List.of());
    }

    public Long bookId() {
        return matchedBook == null ? null : matchedBook.bookId();
    }

    ObservationAnalysis withJudgement(ObservationAnalysisStatus status, ObservationStatusReason reason) {
        return new ObservationAnalysis(status, reason, parsed, matchedBook, confidence, candidates);
    }
}
