package com.__found.smart_library.domain.evaluation.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 회차 종합 평가 실행 1회. 결과가 바뀌지 않았거나 평가 대상이 없어도 실행할 때마다 남기므로, 평가 행의 시각과 달리
 * "마지막으로 종합 평가를 실행한 시각"을 그대로 나타낸다. 저장 후에는 수정하지 않는다.
 */
@Getter
@Entity
@Table(name = "composite_evaluation_run")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CompositeEvaluationRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "run_id")
    private Long id;

    @Column(nullable = false)
    private Long scanSessionId;

    @Column(nullable = false, length = 30)
    private String profileVersion;

    @Column(nullable = false)
    private int totalBooks;

    private Long executedBy;

    @Column(nullable = false)
    private LocalDateTime executedAt;

    private CompositeEvaluationRun(Long scanSessionId, String profileVersion, int totalBooks, Long executedBy,
                                   LocalDateTime executedAt) {
        this.scanSessionId = scanSessionId;
        this.profileVersion = profileVersion;
        this.totalBooks = totalBooks;
        this.executedBy = executedBy;
        this.executedAt = executedAt;
    }

    public static CompositeEvaluationRun of(Long scanSessionId, String profileVersion, int totalBooks,
                                            Long executedBy, LocalDateTime executedAt) {
        return new CompositeEvaluationRun(scanSessionId, profileVersion, totalBooks, executedBy, executedAt);
    }
}
