package com.__found.smart_library.domain.disposal.dto;

import com.__found.smart_library.domain.disposal.entity.DisposalAction;
import com.__found.smart_library.domain.disposal.repository.DisposalDecisionRow;
import com.__found.smart_library.domain.evaluation.query.ShelfInfo;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 폐기 조치 한 건. 도서 정보와 서가는 조회 시점의 현재 값, finalScore 는 조치할 때의 종합 점수다. */
public record DisposalDecisionResponse(
        Long decisionId,
        Long sessionId,
        String sessionName,
        Long evaluationId,
        Long bookId,
        String title,
        String registrationNo,
        String callNumber,
        BigDecimal finalScore,
        DisposalAction decision,
        String memo,
        Long decidedBy,
        LocalDateTime decidedAt,
        ShelfInfo shelf) {

    public static DisposalDecisionResponse from(DisposalDecisionRow r) {
        ShelfInfo shelf = r.shelfId() == null ? null : new ShelfInfo(r.shelfId(), r.shelfCode(), r.zone(), r.floorNo(),
                r.shelfNo(), r.levelNo(), r.mapX(), r.mapY(), r.mapZ());
        return new DisposalDecisionResponse(r.decisionId(), r.sessionId(), r.sessionName(), r.evaluationId(),
                r.bookId(), r.title(), r.registrationNo(), r.callNumber(), r.finalScore(), r.decision(), r.memo(),
                r.decidedBy(), r.decidedAt(), shelf);
    }
}
