package com.__found.smart_library.domain.disposal.entity;

import com.__found.smart_library.global.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 폐기 검토 후보(Backend 종합 평가) 한 건에 대한 사서의 조치. 평가 결과당 최대 1건이다. */
@Getter
@Entity
@Table(name = "disposal_decision")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DisposalDecision extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "decision_id")
    private Long id;

    @Column(nullable = false, updatable = false)
    private Long evaluationId;

    @Column(name = "scan_session_id", nullable = false, updatable = false)
    private Long scanSessionId;

    @Column(nullable = false, updatable = false)
    private Long bookId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DisposalAction decision;

    @Column(length = 500)
    private String memo;

    private BigDecimal finalScore;

    @Column(nullable = false)
    private Long decidedBy;

    @Column(nullable = false)
    private LocalDateTime decidedAt;

    @Version
    @Column(nullable = false)
    private Long version;

    public static DisposalDecision create(Long evaluationId, Long scanSessionId, Long bookId, DisposalAction decision,
                                          String memo, BigDecimal finalScore, Long decidedBy, LocalDateTime now) {
        DisposalDecision d = new DisposalDecision();
        d.evaluationId = evaluationId;
        d.scanSessionId = scanSessionId;
        d.bookId = bookId;
        d.change(decision, memo, finalScore, decidedBy, now);
        return d;
    }

    /** 조치와 메모가 지금 값과 같은가. 같으면 다시 저장해도 바꾸지 않는다. */
    public boolean isSame(DisposalAction decision, String memo) {
        return this.decision == decision && Objects.equals(this.memo, memo);
    }

    public void change(DisposalAction decision, String memo, BigDecimal finalScore, Long decidedBy,
                       LocalDateTime now) {
        this.decision = decision;
        this.memo = memo;
        this.finalScore = finalScore;
        this.decidedBy = decidedBy;
        this.decidedAt = now;
    }
}
