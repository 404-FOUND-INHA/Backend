package com.__found.smart_library.domain.evaluation.run;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * 이 서버가 지금 맡고 있는(대기열에 있거나 실행 중인) 평가 실행. DB 에는 진행 중으로 남아 있는데 여기에 없으면 실패 상태
 * 저장까지 실패했거나 유실된 실행이므로 {@link EvaluationRunReaper} 가 실패로 바꾼다. 단일 서버 기준이다.
 */
@Component
public class EvaluationRunTracker {

    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();

    public void begin(Long runId) {
        inFlight.add(runId);
    }

    public void end(Long runId) {
        inFlight.remove(runId);
    }

    public boolean isInFlight(Long runId) {
        return inFlight.contains(runId);
    }
}
