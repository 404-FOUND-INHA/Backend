package com.__found.smart_library.domain.misplacement.dto;

import com.__found.smart_library.domain.misplacement.entity.MisplacementAction;
import com.__found.smart_library.domain.misplacement.repository.MisplacementDecisionRow;
import java.time.LocalDateTime;

/**
 * 오배치 조치 한 건. detectedShelf 는 도서를 발견한 서가, expectedShelf 는 조치할 때의 정상 배치 서가,
 * currentShelf 는 조회 시점에 도서의 마지막 확인 서가다(이동 완료로 저장하면 정상 배치 서가가 된다).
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
        LocalDateTime decidedAt) {

    public record ShelfRef(Long shelfId, String shelfCode) {
        static ShelfRef of(Long shelfId, String shelfCode) {
            return shelfId == null ? null : new ShelfRef(shelfId, shelfCode);
        }
    }

    public static MisplacementDecisionResponse from(MisplacementDecisionRow r) {
        return new MisplacementDecisionResponse(r.decisionId(), r.sessionId(), r.observationId(), r.bookId(),
                r.title(), r.registrationNo(), r.callNumber(), r.decision(), r.memo(),
                ShelfRef.of(r.detectedShelfId(), r.detectedShelfCode()),
                ShelfRef.of(r.expectedShelfId(), r.expectedShelfCode()),
                ShelfRef.of(r.currentShelfId(), r.currentShelfCode()),
                r.decidedBy(), r.decidedByName(), r.decidedAt());
    }
}
