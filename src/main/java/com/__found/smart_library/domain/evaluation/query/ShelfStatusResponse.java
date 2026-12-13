package com.__found.smart_library.domain.evaluation.query;

import com.__found.smart_library.domain.disposal.entity.DisposalAction;
import com.__found.smart_library.domain.observation.entity.ObservationAnalysisStatus;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 배치도 집계용 회차 스냅샷. 관측한 서가와 도서의 현재 서가는 서로 다를 수 있다. */
public record ShelfStatusResponse(Long sessionId, List<Decision> decisions, Map<Long, Observations> shelves) {
    public record Decision(Long bookId, DisposalAction decision) {}

    /** 자동 정상은 중복 관측을 유지한 채 도서 ID만, 검토·이동 조치를 대조할 때는 관측 ID도 전달한다. */
    public record Observations(List<Long> normalBookIds, List<ExceptionItem> exceptions) {}
    public record ExceptionItem(Long observationId, Long bookId, ObservationAnalysisStatus analysisStatus) {}

    record Row(Long shelfId, Long observationId, Long bookId, ObservationAnalysisStatus analysisStatus) {}

    static ShelfStatusResponse of(Long sessionId, List<Decision> decisions, List<Row> rows) {
        Map<Long, Observations> shelves = new LinkedHashMap<>();
        for (Row row : rows) {
            Observations group = shelves.computeIfAbsent(row.shelfId(),
                    id -> new Observations(new ArrayList<>(), new ArrayList<>()));
            if (row.analysisStatus() == ObservationAnalysisStatus.NORMAL) {
                group.normalBookIds().add(row.bookId());
            } else {
                group.exceptions().add(new ExceptionItem(row.observationId(), row.bookId(), row.analysisStatus()));
            }
        }
        return new ShelfStatusResponse(sessionId, decisions, shelves);
    }
}
