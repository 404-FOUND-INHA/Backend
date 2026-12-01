package com.__found.smart_library.domain.scan.dto;

import com.__found.smart_library.domain.scan.entity.ScanSessionStatus;

/**
 * 회차의 1차 사서 조치 현황과 확정 가능 여부. 자동 분석 집계(GET /analysis)와 별개로, 지금의 검토·오배치 조치 상태를 센다.
 *
 * <ul>
 *   <li>review: 검토 필요(REVIEW_REQUIRED) 관측 전체, 검토 완료, 미처리.</li>
 *   <li>misplaced: 오배치 관측 전체(자동 판정 MISPLACED + 사서 검토 결과 MISPLACED, 관측 단위로 중복 없음), 유효한 이동 완료,
 *     미처리. 검토 전인 관측은 아직 오배치인지 모르므로 포함하지 않는다(검토하면 늘어날 수 있다).</li>
 *   <li>finalizable: 회차가 REVIEW 이고 검토·오배치 미처리가 모두 0이면 true.</li>
 * </ul>
 */
public record ScanActionSummaryResponse(
        Long sessionId,
        ScanSessionStatus status,
        Progress review,
        MisplacedProgress misplaced,
        boolean finalizable
) {

    public record Progress(long total, long reviewed, long remaining) {
        public static Progress of(long total, long reviewed) {
            return new Progress(total, reviewed, total - reviewed);
        }
    }

    public record MisplacedProgress(long total, long relocated, long remaining) {
        public static MisplacedProgress of(long total, long relocated) {
            return new MisplacedProgress(total, relocated, total - relocated);
        }
    }

    public static ScanActionSummaryResponse of(Long sessionId, ScanSessionStatus status, Progress review,
                                               MisplacedProgress misplaced) {
        boolean finalizable = status == ScanSessionStatus.REVIEW && review.remaining() == 0
                && misplaced.remaining() == 0;
        return new ScanActionSummaryResponse(sessionId, status, review, misplaced, finalizable);
    }
}
