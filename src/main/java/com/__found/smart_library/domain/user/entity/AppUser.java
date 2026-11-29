package com.__found.smart_library.domain.user.entity;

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
import org.hibernate.annotations.OptimisticLock;
import java.time.LocalDateTime;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.AccessLevel;

@Getter
@Entity
@Table(name = "app_user")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AppUser extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "user_id")
    private Long id;

    @Column(nullable = false)
    private String email;

    @Column(nullable = false)
    private String passwordHash;

    @Column(nullable = false, length = 50)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private UserRole role;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private UserStatus status;

    /** 동시 수정 감지용. 탈퇴 상태를 다른 요청이 덮어쓰지 못하게 한다. */
    @Version
    @Column(nullable = false)
    private Long version;

    /** 로그인 시각 갱신은 버전 충돌 대상에서 제외한다(동시 로그인 허용). */
    @OptimisticLock(excluded = true)
    private LocalDateTime lastLoginAt;

    private LocalDateTime withdrawnAt;

    /** 담당 자료실(shelf.zone). 선택 사항이다. */
    @Column(name = "assigned_zone", length = 30)
    private String zone;

    /** 사서 권한 신청 상태. 신청하지 않았으면 null 이다. */
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private LibrarianRequestStatus librarianRequestStatus;

    private LocalDateTime librarianRequestedAt;

    private LocalDateTime librarianReviewedAt;

    private Long librarianReviewedBy;

    @Builder
    private AppUser(String email, String passwordHash, String name, UserRole role) {
        this.email = email;
        this.passwordHash = passwordHash;
        this.name = name;
        this.role = role;
        this.status = UserStatus.ACTIVE;
    }

    public boolean isActive() {
        return status == UserStatus.ACTIVE;
    }

    public void recordLogin() {
        this.lastLoginAt = LocalDateTime.now();
    }

    /** 담당 자료실을 정한다. null 이면 지정하지 않는다. */
    public void assignZone(String zone) {
        this.zone = zone;
    }

    /** 사서 권한을 신청한다. 승인 전까지 역할은 그대로다. */
    public void requestLibrarian() {
        this.librarianRequestStatus = LibrarianRequestStatus.PENDING;
        this.librarianRequestedAt = LocalDateTime.now();
    }

    public boolean hasPendingLibrarianRequest() {
        return librarianRequestStatus == LibrarianRequestStatus.PENDING;
    }

    /** 사서 권한 신청을 승인해 LIBRARIAN 역할을 준다. 대기 중인 신청인지는 호출하는 쪽이 확인한다. */
    public void approveLibrarian(Long reviewerId) {
        this.role = UserRole.LIBRARIAN;
        reviewLibrarian(LibrarianRequestStatus.APPROVED, reviewerId);
    }

    /** 사서 권한 신청을 반려한다. 역할은 그대로다. */
    public void rejectLibrarian(Long reviewerId) {
        reviewLibrarian(LibrarianRequestStatus.REJECTED, reviewerId);
    }

    private void reviewLibrarian(LibrarianRequestStatus result, Long reviewerId) {
        this.librarianRequestStatus = result;
        this.librarianReviewedAt = LocalDateTime.now();
        this.librarianReviewedBy = reviewerId;
    }

    public void withdraw() {
        this.status = UserStatus.WITHDRAWN;
        this.withdrawnAt = LocalDateTime.now();
    }
}
