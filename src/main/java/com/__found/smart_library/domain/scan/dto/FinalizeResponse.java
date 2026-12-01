package com.__found.smart_library.domain.scan.dto;

import com.__found.smart_library.domain.scan.entity.ScanSession;
import com.__found.smart_library.domain.scan.entity.ScanSessionStatus;
import java.time.LocalDateTime;

/**
 * 회차 확정 결과. summary 의 값은 모두 건수이다.
 *
 * <ul>
 *   <li>confirmedBooks: 점검에서 위치가 확인되어 BOOK 에 반영한 도서 수(자동 정상·오배치 + 사서가 도서를 확정한 것)</li>
 *   <li>locationChanged: 그중 마지막 확인 서가가 실제로 바뀐 도서 수</li>
 *   <li>relocated: 오배치였으나 사서가 이동 완료해 발견 서가 대신 정상 배치 서가로 반영한 도서 수</li>
 *   <li>restoredFromMissing: 소재불명이었다가 찾아서 정상으로 되돌린 도서 수</li>
 *   <li>unidentified / excluded: 사서가 식별 불가·제외로 처리해 BOOK 에 반영하지 않은 관측 수</li>
 *   <li>missingCandidates: 점검에서 발견되지 않아 새로 만든 소재불명 후보 수</li>
 * </ul>
 */
public record FinalizeResponse(
        Long sessionId,
        ScanSessionStatus status,
        LocalDateTime finalizedAt,
        Long finalizedBy,
        Summary summary
) {

    public record Summary(long confirmedBooks, long locationChanged, long restoredFromMissing,
                          long unidentified, long excluded,
                          long missingCandidates, long relocated) {
    }

    public static FinalizeResponse of(ScanSession session, Summary summary) {
        return new FinalizeResponse(session.getId(), session.getStatus(), session.getFinalizedAt(),
                session.getFinalizedBy(), summary);
    }
}
