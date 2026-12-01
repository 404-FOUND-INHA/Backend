package com.__found.smart_library.domain.misplacement.entity;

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
import java.time.LocalDateTime;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 오배치 관측 한 건에 대한 사서의 조치(관측당 최대 1건). 회차 확정 전(REVIEW)에 기록만 하고, 도서 위치는 회차 확정 때 반영한다.
 * 사서 검토가 바뀌거나 취소되면 무효로 표시하며 기록은 남긴다. 다른 테이블은 ID 로 보관한다.
 */
@Getter
@Entity
@Table(name = "misplacement_decision")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MisplacementDecision extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "decision_id")
    private Long id;

    @Column(nullable = false, updatable = false)
    private Long observationId;

    @Column(name = "scan_session_id", nullable = false, updatable = false)
    private Long scanSessionId;

    /** 조치할 때의 대상 도서. 검토로 도서가 바뀐 뒤 다시 저장하면 바뀐다. */
    @Column(nullable = false)
    private Long bookId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MisplacementAction decision;

    @Column(length = 500)
    private String memo;

    @Column(nullable = false, updatable = false)
    private Long detectedShelfId;

    private Long expectedShelfId;

    /** (이전 방식) 확정 후 조치로 도서를 옮겼을 때의 기록. 확정 전 조치에서는 쓰지 않으며 기존 기록 조회용으로만 남긴다. */
    @Column(updatable = false, insertable = false)
    private Long movedFromShelfId;

    @Column(updatable = false, insertable = false)
    private Long movedToShelfId;

    @Column(updatable = false, insertable = false)
    private Long movedBookVersion;

    /** 사서 검토 변경·취소로 무효가 된 시각. null 이면 무효 표시가 없다(유효 여부는 현재 데이터와도 비교해야 한다). */
    private LocalDateTime invalidatedAt;

    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    private MisplacementInvalidReason invalidatedReason;

    @Column(nullable = false)
    private Long decidedBy;

    @Column(nullable = false)
    private LocalDateTime decidedAt;

    @Version
    @Column(nullable = false)
    private Long version;

    public static MisplacementDecision create(Long observationId, Long scanSessionId, Long bookId,
                                              Long detectedShelfId, MisplacementAction decision, String memo,
                                              Long expectedShelfId, Long decidedBy, LocalDateTime now) {
        MisplacementDecision d = new MisplacementDecision();
        d.observationId = observationId;
        d.scanSessionId = scanSessionId;
        d.detectedShelfId = detectedShelfId;
        d.change(bookId, decision, memo, expectedShelfId, decidedBy, now);
        return d;
    }

    /** 같은 내용으로 다시 저장하는 것인가. 무효 표시가 있거나 대상 도서·정상 배치 서가가 바뀌었으면 다른 저장이다. */
    public boolean isSame(Long bookId, MisplacementAction decision, String memo, Long expectedShelfId) {
        return invalidatedAt == null && Objects.equals(this.bookId, bookId) && this.decision == decision
                && Objects.equals(this.memo, memo) && Objects.equals(this.expectedShelfId, expectedShelfId);
    }

    /** 조치를 새로 기록한다. 무효 표시는 지운다(사서가 현재 상태를 보고 다시 조치한 것이다). */
    public void change(Long bookId, MisplacementAction decision, String memo, Long expectedShelfId, Long decidedBy,
                       LocalDateTime now) {
        this.bookId = bookId;
        this.decision = decision;
        this.memo = memo;
        this.expectedShelfId = expectedShelfId;
        this.decidedBy = decidedBy;
        this.decidedAt = now;
        this.invalidatedAt = null;
        this.invalidatedReason = null;
    }

    /** 사서 검토 변경·취소로 무효 표시한다. 이미 무효면 처음 표시를 유지한다. */
    public boolean invalidate(MisplacementInvalidReason reason, LocalDateTime now) {
        if (invalidatedAt != null) {
            return false;
        }
        this.invalidatedAt = now;
        this.invalidatedReason = reason;
        return true;
    }
}
