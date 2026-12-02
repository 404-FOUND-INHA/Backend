package com.__found.smart_library.domain.evaluation.run;

import com.__found.smart_library.global.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.List;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** 회차 가치평가 실행 1회. 진행 권수와 상태를 DB 에 남겨 화면 이탈·새로고침과 무관하게 조회할 수 있다. */
@Getter
@Entity
@Table(name = "evaluation_run")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class EvaluationRun extends BaseEntity {

    private static final int MAX_ERROR_LENGTH = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "run_id")
    private Long id;

    @Column(nullable = false)
    private Long scanSessionId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private EvaluationRunStatus status;

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private EvaluationStage stage;

    private int totalBooks;
    private int processedBooks;
    private int jevSucceeded;
    private int jevFailed;
    private int evaluatedBooks;
    private int notEvaluable;
    private int disposalCandidates;

    @JdbcTypeCode(SqlTypes.JSON)
    private List<Failure> failures;

    @Column(length = MAX_ERROR_LENGTH)
    private String errorMessage;

    private Long requestedBy;
    private LocalDateTime startedAt;
    private LocalDateTime completedAt;

    /** JEV 평가에 실패한 도서와 사유. */
    public record Failure(Long bookId, String reason) {
    }

    public static EvaluationRun pending(Long scanSessionId, Long requestedBy) {
        EvaluationRun run = new EvaluationRun();
        run.scanSessionId = scanSessionId;
        run.requestedBy = requestedBy;
        run.status = EvaluationRunStatus.PENDING;
        return run;
    }

    public void start(LocalDateTime now) {
        this.status = EvaluationRunStatus.RUNNING;
        this.stage = EvaluationStage.JEV;
        this.startedAt = now;
    }

    /** JEV 단계 시작 시 대상 수와 이미 평가된(재사용하는) 도서 수를 기록한다. */
    public void jevTargets(int total, int alreadyEvaluated) {
        this.totalBooks = total;
        this.jevSucceeded = alreadyEvaluated;
        this.jevFailed = 0;
        this.processedBooks = alreadyEvaluated;
    }

    public void jevSucceeded() {
        this.jevSucceeded++;
        this.processedBooks++;
    }

    public void jevFailed() {
        this.jevFailed++;
        this.processedBooks++;
    }

    public void toComposite() {
        this.stage = EvaluationStage.COMPOSITE;
    }

    public void completeComposite(int evaluated, int notEvaluable, int disposalCandidates,
                                  List<Failure> failures, LocalDateTime now) {
        this.evaluatedBooks = evaluated;
        this.notEvaluable = notEvaluable;
        this.disposalCandidates = disposalCandidates;
        this.failures = failures.isEmpty() ? null : failures;
        this.status = failures.isEmpty() ? EvaluationRunStatus.COMPLETED : EvaluationRunStatus.PARTIALLY_FAILED;
        this.errorMessage = null;
        this.completedAt = now;
    }

    public void fail(String message, List<Failure> failures, LocalDateTime now) {
        this.status = EvaluationRunStatus.FAILED;
        this.failures = failures == null || failures.isEmpty() ? null : failures;
        this.errorMessage = message == null ? null
                : message.length() > MAX_ERROR_LENGTH ? message.substring(0, MAX_ERROR_LENGTH) : message;
        this.completedAt = now;
    }
}
