package com.__found.smart_library.domain.misplacement.dto;

import com.__found.smart_library.domain.misplacement.entity.MisplacementAction;
import com.__found.smart_library.domain.misplacement.entity.MisplacementInvalidReason;
import com.__found.smart_library.domain.misplacement.repository.MisplacementDecisionRow;
import com.__found.smart_library.domain.misplacement.service.MisplacementValidity;
import com.__found.smart_library.domain.observation.entity.ObservationAnalysisStatus;
import com.__found.smart_library.domain.observation.entity.ObservationStatusReason;
import com.__found.smart_library.domain.review.entity.ReviewFinalStatus;
import java.time.LocalDateTime;

/**
 * 오배치 조치 한 건.
 *
 * <ul>
 *   <li>detectedShelf: 도서를 발견한 서가. expectedShelf: 조치할 때의 정상 배치 서가.</li>
 *   <li>currentShelf: 조회 시점의 도서 마지막 확인 서가. 회차 확정 전에는 이전 점검 기준이고, 확정하면 유효한 이동 완료
 *     도서는 정상 배치 서가가 된다.</li>
 *   <li>조치 이전 상태: analysisStatus·statusReason(자동 분석, 불변)과 reviewFinalStatus(사서 검토 결과, 검토 전·자동 판정이면 null).</li>
 *   <li>effective: 유효한 이동 완료인가(화면에서 정상으로 표시하고 오배치 수량에서 뺀다). 아니면 invalidReason 에 이유가 있다.
 *     invalidatedAt 은 검토 변경·취소로 무효 표시된 시각이다.</li>
 * </ul>
 */
public record MisplacementDecisionResponse(
        Long decisionId,
        Long sessionId,
        Long observationId,
        Long bookId,
        String title,
        String registrationNo,
        String callNumber,
        MisplacementAction decision,
        String memo,
        ShelfRef detectedShelf,
        ShelfRef expectedShelf,
        ShelfRef currentShelf,
        Long decidedBy,
        String decidedByName,
        LocalDateTime decidedAt,
        ObservationAnalysisStatus analysisStatus,
        ObservationStatusReason statusReason,
        ReviewFinalStatus reviewFinalStatus,
        boolean effective,
        MisplacementInvalidReason invalidReason,
        LocalDateTime invalidatedAt) {

    public record ShelfRef(Long shelfId, String shelfCode) {
        static ShelfRef of(Long shelfId, String shelfCode) {
            return shelfId == null ? null : new ShelfRef(shelfId, shelfCode);
        }
    }

    public static MisplacementDecisionResponse from(MisplacementDecisionRow r) {
        Long target = MisplacementValidity.targetBookId(r.analysisStatus(), r.observationBookId(),
                r.reviewFinalStatus(), r.reviewFinalBookId());
        MisplacementInvalidReason invalid = MisplacementValidity.invalidReason(r.decision(), r.invalidatedReason(),
                target, r.bookId(), r.expectedShelfId(), r.bookExpectedShelfId());
        return new MisplacementDecisionResponse(r.decisionId(), r.sessionId(), r.observationId(), r.bookId(),
                r.title(), r.registrationNo(), r.callNumber(), r.decision(), r.memo(),
                ShelfRef.of(r.detectedShelfId(), r.detectedShelfCode()),
                ShelfRef.of(r.expectedShelfId(), r.expectedShelfCode()),
                ShelfRef.of(r.currentShelfId(), r.currentShelfCode()),
                r.decidedBy(), r.decidedByName(), r.decidedAt(),
                r.analysisStatus(), r.statusReason(), r.reviewFinalStatus(),
                invalid == null, invalid, r.invalidatedAt());
    }
}
