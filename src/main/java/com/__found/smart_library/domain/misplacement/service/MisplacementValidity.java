package com.__found.smart_library.domain.misplacement.service;

import com.__found.smart_library.domain.misplacement.entity.MisplacementAction;
import com.__found.smart_library.domain.misplacement.entity.MisplacementInvalidReason;
import com.__found.smart_library.domain.observation.entity.ObservationAnalysisStatus;
import com.__found.smart_library.domain.review.entity.ReviewFinalStatus;
import java.util.Objects;

/**
 * 오배치 판정과 조치 유효성 규칙(순수 함수). 조치 현황·회차 확정 쿼리(MisplacementTargetRepository)와 같은 규칙이다.
 *
 * <p>오배치 관측: 자동 분석이 MISPLACED 이거나, REVIEW_REQUIRED 관측을 사서가 MISPLACED 로 확정한 것. 대상 도서는 각각
 * 자동 매칭 도서, 사서가 확정한 도서다.
 *
 * <p>유효한 이동 완료: RELOCATED 이고, 무효 표시(검토 변경·취소)가 없고, 조치한 도서가 지금의 대상 도서와 같고,
 * 조치할 때의 정상 배치 서가가 도서의 현재 정상 배치 서가와 같다.
 */
public final class MisplacementValidity {

    private MisplacementValidity() {
    }

    /** 관측의 현재 오배치 대상 도서. 오배치가 아니면 null. */
    public static Long targetBookId(ObservationAnalysisStatus analysisStatus, Long observationBookId,
                                    ReviewFinalStatus reviewFinalStatus, Long reviewFinalBookId) {
        if (analysisStatus == ObservationAnalysisStatus.MISPLACED) {
            return observationBookId;
        }
        if (analysisStatus == ObservationAnalysisStatus.REVIEW_REQUIRED
                && reviewFinalStatus == ReviewFinalStatus.MISPLACED) {
            return reviewFinalBookId;
        }
        return null;
    }

    /** 조치가 유효한 이동 완료가 아닌 이유. 유효하면 null. 저장된 무효 표시를 가장 먼저 본다. */
    public static MisplacementInvalidReason invalidReason(MisplacementAction decision,
                                                          MisplacementInvalidReason storedReason,
                                                          Long targetBookId, Long decisionBookId,
                                                          Long decisionExpectedShelfId,
                                                          Long currentExpectedShelfId) {
        if (storedReason != null) {
            return storedReason;
        }
        if (targetBookId == null) {
            return MisplacementInvalidReason.NOT_MISPLACED;
        }
        if (!Objects.equals(targetBookId, decisionBookId)) {
            return MisplacementInvalidReason.BOOK_CHANGED;
        }
        if (currentExpectedShelfId == null || !Objects.equals(decisionExpectedShelfId, currentExpectedShelfId)) {
            return MisplacementInvalidReason.EXPECTED_SHELF_CHANGED;
        }
        if (decision != MisplacementAction.RELOCATED) {
            return MisplacementInvalidReason.NOT_RELOCATED;
        }
        return null;
    }
}
