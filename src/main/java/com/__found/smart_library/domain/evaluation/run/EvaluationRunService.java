package com.__found.smart_library.domain.evaluation.run;

import com.__found.smart_library.domain.disposal.repository.DisposalDecisionRepository;
import com.__found.smart_library.domain.evaluation.entity.EvaluationType;
import com.__found.smart_library.domain.evaluation.jev.JevEvaluationService;
import com.__found.smart_library.domain.evaluation.jev.JevProperties;
import com.__found.smart_library.domain.evaluation.repository.BookEvaluationRepository;
import com.__found.smart_library.domain.evaluation.service.SessionBookResolver;
import com.__found.smart_library.domain.scan.entity.ScanSession;
import com.__found.smart_library.domain.scan.entity.ScanSessionStatus;
import com.__found.smart_library.domain.scan.repository.ScanSessionRepository;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.domain.evaluation.composite.CompositeEvaluationService;
import com.__found.smart_library.global.exception.ErrorCode;
import com.__found.smart_library.global.lock.PostgresAdvisoryLock;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 회차 가치평가의 등록·재시도·상태 조회. 실제 실행은 {@link EvaluationRunExecutor} 가 별도 스레드에서 한다.
 *
 * <p>회차 확정 트랜잭션 안에서 PENDING 실행을 같이 저장하므로, 확정이 커밋되면 평가 작업도 반드시 기록되어 누락되지 않는다.
 * 실행은 커밋 이후에 시작한다. 한 회차의 진행 중 실행은 DB 유니크 인덱스로 하나만 허용한다.
 */
@Slf4j
@Service
public class EvaluationRunService {

    private final EvaluationRunRepository runRepository;
    private final EvaluationRunProgress progress;
    private final EvaluationRunTracker tracker;
    private final EvaluationRunExecutor executor;
    private final ScanSessionRepository scanSessionRepository;
    private final SessionBookResolver sessionBookResolver;
    private final BookEvaluationRepository evaluationRepository;
    private final JevEvaluationService jevService;
    private final JevProperties jevProperties;
    private final DisposalDecisionRepository disposalDecisionRepository;
    private final PostgresAdvisoryLock advisoryLock;
    private final boolean autoStart;

    public EvaluationRunService(EvaluationRunRepository runRepository, EvaluationRunProgress progress,
                                EvaluationRunTracker tracker, EvaluationRunExecutor executor, ScanSessionRepository scanSessionRepository,
                                SessionBookResolver sessionBookResolver, BookEvaluationRepository evaluationRepository,
                                JevEvaluationService jevService, JevProperties jevProperties,
                                DisposalDecisionRepository disposalDecisionRepository, PostgresAdvisoryLock advisoryLock,
                                @Value("${app.evaluation.auto-start:true}") boolean autoStart) {
        this.runRepository = runRepository;
        this.progress = progress;
        this.tracker = tracker;
        this.executor = executor;
        this.scanSessionRepository = scanSessionRepository;
        this.sessionBookResolver = sessionBookResolver;
        this.evaluationRepository = evaluationRepository;
        this.jevService = jevService;
        this.jevProperties = jevProperties;
        this.disposalDecisionRepository = disposalDecisionRepository;
        this.advisoryLock = advisoryLock;
        this.autoStart = autoStart;
    }

    /** 회차 확정 트랜잭션 안에서 부른다. 평가 실행을 PENDING 으로 저장하고, 확정이 커밋된 뒤에 비동기로 시작한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void registerOnFinalize(Long sessionId, Long userId) {
        if (!autoStart) {
            return;
        }
        EvaluationRun run = runRepository.saveAndFlush(EvaluationRun.pending(sessionId, userId));
        startAfterCommit(run.getId());
    }

    /**
     * 평가를 다시 실행한다(사서). 확정된 회차의 FAILED·PARTIALLY_FAILED 실행을 재시도하거나, 자동 평가 도입 이전에 확정되어
     * 실행 이력이 없는 회차를 처음 평가한다. JEV 결과가 있는 도서는 다시 호출하지 않는다.
     */
    @Transactional
    public EvaluationStatusResponse retry(Long sessionId, Long userId) {
        ScanSession session = scanSessionRepository.findById(sessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SCAN_SESSION_NOT_FOUND));
        if (session.getStatus() != ScanSessionStatus.COMPLETED) {
            throw new BusinessException(ErrorCode.EVALUATION_SESSION_NOT_COMPLETED);
        }
        // 폐기 조치 저장(decide)과 같은 락을 조치 확인 전에 잡고, 평가 실행 저장이 커밋될 때까지 유지한다.
        // 그래야 조치와 재평가 등록이 동시에 성공해 판정과 조치가 어긋나는 일이 없다.
        advisoryLock.lock(CompositeEvaluationService.COMPOSITE_LOCK_NAMESPACE, String.valueOf(sessionId));
        EvaluationRun latest = runRepository.findFirstByScanSessionIdOrderByIdDesc(sessionId).orElse(null);
        if (latest != null && latest.getStatus().isActive()) {
            throw new BusinessException(ErrorCode.EVALUATION_RUN_IN_PROGRESS);
        }
        if (latest != null && latest.getStatus() == EvaluationRunStatus.COMPLETED) {
            throw new BusinessException(ErrorCode.EVALUATION_ALREADY_COMPLETED);
        }
        assertNoDisposalDecision(sessionId);
        if (jevService.isRunning(sessionId)) {
            throw new BusinessException(ErrorCode.JEV_EVALUATION_IN_PROGRESS);
        }
        if (!jevProperties.enabled() && needsJev(sessionId)) {
            throw new BusinessException(ErrorCode.JEV_NOT_CONFIGURED);
        }
        EvaluationRun run;
        try {
            run = runRepository.saveAndFlush(EvaluationRun.pending(sessionId, userId));
        } catch (DataIntegrityViolationException e) {
            throw new BusinessException(ErrorCode.EVALUATION_RUN_IN_PROGRESS);
        }
        startAfterCommit(run.getId());
        return EvaluationStatusResponse.of(session.getStatus(), run);
    }

    /** 가장 최근 실행의 상태. 조회만 하며 외부 호출은 하지 않는다. */
    @Transactional(readOnly = true)
    public EvaluationStatusResponse getStatus(Long sessionId) {
        ScanSession session = scanSessionRepository.findById(sessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SCAN_SESSION_NOT_FOUND));
        return runRepository.findFirstByScanSessionIdOrderByIdDesc(sessionId)
                .map(run -> EvaluationStatusResponse.of(session.getStatus(), run))
                .orElseGet(() -> EvaluationStatusResponse.notStarted(sessionId, session.getStatus()));
    }

    /** 비동기 평가가 진행 중이면 기존 동기 평가 API 를 막는다(같은 도서를 두 번 평가하지 않도록). */
    @Transactional(readOnly = true)
    public void assertNoActiveRun(Long sessionId) {
        if (runRepository.existsByScanSessionIdAndStatusIn(sessionId, EvaluationRunStatus.ACTIVE_STATUSES)) {
            throw new BusinessException(ErrorCode.EVALUATION_RUN_IN_PROGRESS);
        }
    }

    /**
     * 동기 JEV 평가의 진입을 직렬화한다. retry·종합 평가와 같은 락 안에서 활성 실행을 확인하고 진행 중 표시를 선점하므로,
     * 검사 직후 retry 가 PENDING 을 커밋하거나 반대로 동기 평가가 JEV 를 먼저 시작하는 틈이 없다.
     * 선점에 성공하면 호출한 쪽이 평가 후 {@code jevService.release} 로 해제해야 한다.
     */
    @Transactional
    public void claimSyncJev(Long sessionId) {
        advisoryLock.lock(CompositeEvaluationService.COMPOSITE_LOCK_NAMESPACE, String.valueOf(sessionId));
        // 확정 여부를 활성 실행보다 먼저 본다. 회차 확정은 상태 변경과 자동 평가 등록을 한 트랜잭션으로 커밋하므로,
        // 확정을 봤다면 그 실행도 보이고, 확정 전이라면 여기서 거부된다(확정 직전에 선점해 자동 평가를 실패시키지 못한다).
        ScanSession session = scanSessionRepository.findById(sessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SCAN_SESSION_NOT_FOUND));
        if (session.getStatus() != ScanSessionStatus.COMPLETED) {
            throw new BusinessException(ErrorCode.JEV_SESSION_NOT_COMPLETED);
        }
        assertNoActiveRun(sessionId);
        if (!jevService.tryClaim(sessionId)) {
            throw new BusinessException(ErrorCode.JEV_EVALUATION_IN_PROGRESS);
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    jevService.release(sessionId);   // 커밋되지 않았으면 선점을 되돌린다
                }
            }
        });
    }

    /** 종합 평가를 다시 실행해도 되는지: 비동기 평가가 진행 중이 아니고, 폐기 조치가 저장되지 않은 회차여야 한다. */
    @Transactional(readOnly = true)
    public void assertReevaluable(Long sessionId) {
        assertNoActiveRun(sessionId);
        assertNoDisposalDecision(sessionId);
    }

    /** 폐기 조치가 저장된 뒤에 재평가하면 판정과 조치가 어긋나므로 막는다(기존 조치·평가 기록은 그대로 둔다). */
    private void assertNoDisposalDecision(Long sessionId) {
        if (disposalDecisionRepository.existsByScanSessionId(sessionId)) {
            throw new BusinessException(ErrorCode.EVALUATION_LOCKED_BY_DISPOSAL);
        }
    }

    private boolean needsJev(Long sessionId) {
        Set<Long> bookIds = sessionBookResolver.findConfirmedBookIds(sessionId);
        return !bookIds.isEmpty() && evaluationRepository
                .findEvaluatedBookIds(sessionId, EvaluationType.JEV, bookIds).size() < bookIds.size();
    }

    private void startAfterCommit(Long runId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                // 이 시점은 이미 커밋된 트랜잭션이므로, 실패 상태는 REQUIRES_NEW 로 따로 저장해야 DB 에 반영된다.
                // 어떤 경우에도 예외를 밖으로 던지지 않는다(이미 성공한 확정·재시도 응답에 영향을 주지 않는다).
                tracker.begin(runId);
                try {
                    executor.execute(runId);
                } catch (Throwable e) {
                    tracker.end(runId);
                    log.error("가치평가 실행을 시작하지 못했습니다 runId={}", runId, e);
                    try {
                        progress.markFailed(runId, "평가 작업을 시작하지 못했습니다. 재시도해 주세요.", null);
                    } catch (RuntimeException saveError) {
                        log.error("가치평가 실패 상태를 저장하지 못했습니다 runId={}", runId, saveError);
                    }
                }
            }
        });
    }
}
