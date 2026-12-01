package com.__found.smart_library.domain.misplacement.repository;

import com.__found.smart_library.domain.misplacement.entity.MisplacementAction;
import java.time.LocalDateTime;

/** 오배치 조치 한 행(조치·도서·서가·조치자를 한 번에 읽는다). 서가가 없으면 해당 서가 필드가 null 이다. */
public record MisplacementDecisionRow(
        Long decisionId, Long sessionId, Long observationId, Long bookId, String title, String registrationNo,
        String callNumber, MisplacementAction decision, String memo, Long detectedShelfId, String detectedShelfCode,
        Long expectedShelfId, String expectedShelfCode, Long currentShelfId, String currentShelfCode,
        Long decidedBy, String decidedByName, LocalDateTime decidedAt) {
}
