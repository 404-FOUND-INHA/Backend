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

/** 점검이 확정된 회차의 오배치 관측 한 건에 대한 사서의 조치. 관측당 최대 1건이다. 다른 테이블은 ID 로 보관한다. */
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

    @Column(nullable = false, updatable = false)
    private Long bookId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MisplacementAction decision;

    @Column(length = 500)
    private String memo;

    @Column(nullable = false, updatable = false)
    private Long detectedShelfId;

    private Long expectedShelfId;

    /** 이 조치가 도서의 현재 서가를 바꿨다면 바꾸기 전 서가. 도서를 옮기지 않았거나 되돌렸으면 null(아래 두 값도 같다). */
    private Long movedFromShelfId;

    /** 이 조치가 도서를 옮긴 서가. 지금의 정상 배치 서가(expectedShelfId)와 다를 수 있다. */
    private Long movedToShelfId;

    /** 옮긴 직후 도서의 version. 그 뒤 도서가 바뀌지 않았을 때만 되돌린다. */
    private Long movedBookVersion;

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
        d.bookId = bookId;
        d.detectedShelfId = detectedShelfId;
        d.change(decision, memo, expectedShelfId, decidedBy, now);
        return d;
    }

    /** 조치와 메모가 지금 값과 같은가. 같으면 다시 저장해도 바꾸지 않는다. */
    public boolean isSame(MisplacementAction decision, String memo) {
        return this.decision == decision && Objects.equals(this.memo, memo);
    }

    public void change(MisplacementAction decision, String memo, Long expectedShelfId, Long decidedBy,
                       LocalDateTime now) {
        this.decision = decision;
        this.memo = memo;
        this.expectedShelfId = expectedShelfId;
        this.decidedBy = decidedBy;
        this.decidedAt = now;
    }

    /** 이 조치로 도서를 옮겼음을 기록한다. */
    public void recordMove(Long fromShelfId, Long toShelfId, Long bookVersion) {
        this.movedFromShelfId = fromShelfId;
        this.movedToShelfId = toShelfId;
        this.movedBookVersion = bookVersion;
    }

    /** 옮긴 기록을 지운다(되돌렸거나, 이후 바뀐 위치를 존중해 되돌리지 않기로 한 경우). */
    public void clearMove() {
        recordMove(null, null, null);
    }

    public boolean hasMove() {
        return movedFromShelfId != null;
    }
}
