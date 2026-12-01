package com.__found.smart_library.domain.misplacement.repository;

import com.__found.smart_library.domain.misplacement.entity.MisplacementAction;
import com.__found.smart_library.domain.misplacement.entity.MisplacementInvalidReason;
import com.__found.smart_library.domain.observation.entity.ObservationAnalysisStatus;
import com.__found.smart_library.domain.observation.entity.ObservationStatusReason;
import com.__found.smart_library.domain.review.entity.ReviewFinalStatus;
import java.time.LocalDateTime;

/**
 * 오배치 조치 한 행(조치·관측·검토·도서·서가·조치자를 한 번에 읽는다). 서가가 없으면 해당 서가 필드가 null 이다.
 * targetBookId 는 관측의 현재 오배치 대상 도서를 계산하기 위한 값이다(자동 매칭 도서·검토 확정 도서).
 */
public record MisplacementDecisionRow(
        Long decisionId, Long sessionId, Long observationId, Long bookId, String title, String registrationNo,
        String callNumber, MisplacementAction decision, String memo, Long detectedShelfId, String detectedShelfCode,
        Long expectedShelfId, String expectedShelfCode, Long currentShelfId, String currentShelfCode,
        Long decidedBy, String decidedByName, LocalDateTime decidedAt,
        ObservationAnalysisStatus analysisStatus, ObservationStatusReason statusReason, Long observationBookId,
        ReviewFinalStatus reviewFinalStatus, Long reviewFinalBookId, Long bookExpectedShelfId,
        LocalDateTime invalidatedAt, MisplacementInvalidReason invalidatedReason) {
}
