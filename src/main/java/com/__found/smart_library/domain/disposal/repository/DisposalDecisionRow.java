package com.__found.smart_library.domain.disposal.repository;

import com.__found.smart_library.domain.disposal.entity.DisposalAction;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 조치 목록 한 행(조치·회차·도서·현재 서가를 한 번에 읽는다). 서가가 없으면 서가 필드가 모두 null 이다. */
public record DisposalDecisionRow(
        Long decisionId, Long sessionId, String sessionName, Long evaluationId, Long bookId, String title,
        String registrationNo, String callNumber, BigDecimal finalScore, DisposalAction decision, String memo,
        Long decidedBy, LocalDateTime decidedAt, Long shelfId, String shelfCode, String zone, Integer floorNo,
        Integer shelfNo, Integer levelNo, BigDecimal mapX, BigDecimal mapY, BigDecimal mapZ) {
}
