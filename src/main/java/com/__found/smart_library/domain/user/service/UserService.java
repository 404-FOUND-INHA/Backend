package com.__found.smart_library.domain.user.service;

import com.__found.smart_library.domain.audit.entity.AuditLog;
import com.__found.smart_library.domain.audit.repository.AuditLogRepository;
import com.__found.smart_library.domain.auth.store.AuthSessionStore;
import com.__found.smart_library.domain.user.dto.LibrarianRequestReviewRequest;
import com.__found.smart_library.domain.user.dto.UserResponse;
import com.__found.smart_library.domain.user.entity.AppUser;
import com.__found.smart_library.domain.user.entity.LibrarianRequestStatus;
import com.__found.smart_library.domain.user.entity.UserStatus;
import com.__found.smart_library.domain.user.repository.AppUserRepository;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class UserService {

    private final AppUserRepository userRepository;
    private final AuthSessionStore sessionStore;
    private final AuditLogRepository auditLogRepository;

    public UserResponse getMe(Long userId) {
        return UserResponse.from(findActive(userId));
    }

    /** 회원탈퇴: 계정을 WITHDRAWN 으로 바꾸고(소프트 삭제) 모든 세션을 폐기한다. */
    @Transactional
    public void withdraw(Long userId) {
        AppUser user = findActive(userId);
        user.withdraw();
        sessionStore.revokeAllByUser(userId);
    }

    /** 승인을 기다리는 사서 권한 신청(탈퇴한 사용자 제외). 먼저 신청한 순이다. */
    public List<UserResponse> pendingLibrarianRequests() {
        return userRepository.findByStatusAndLibrarianRequestStatusOrderByLibrarianRequestedAtAscIdAsc(
                        UserStatus.ACTIVE, LibrarianRequestStatus.PENDING)
                .stream().map(UserResponse::from).toList();
    }

    /**
     * 사서 권한 신청을 승인하거나 반려한다. 대기 중인 신청만 처리할 수 있고, 동시에 처리하면 @Version 으로 한 요청만 성공한다.
     * 승인한 역할은 그 사용자의 다음 토큰 재발급(Refresh) 또는 재로그인부터 적용된다.
     */
    @Transactional
    public UserResponse reviewLibrarianRequest(Long userId, LibrarianRequestReviewRequest.Decision decision,
                                               Long reviewerId) {
        AppUser user = findActive(userId);
        if (!user.hasPendingLibrarianRequest()) {
            throw new BusinessException(ErrorCode.LIBRARIAN_REQUEST_NOT_PENDING);
        }
        Map<String, Object> before = auditData(user);
        if (decision == LibrarianRequestReviewRequest.Decision.APPROVE) {
            user.approveLibrarian(reviewerId);
        } else {
            user.rejectLibrarian(reviewerId);
        }
        userRepository.flush();
        auditLogRepository.save(AuditLog.builder()
                .actorId(reviewerId)
                .entityType(AuditLog.ENTITY_APP_USER)
                .entityId(user.getId())
                .action(AuditLog.ACTION_STATUS_CHANGE)
                .beforeData(before)
                .afterData(auditData(user))
                .build());
        return UserResponse.from(user);
    }

    private static Map<String, Object> auditData(AppUser user) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("role", user.getRole().name());
        data.put("librarianRequestStatus", user.getLibrarianRequestStatus().name());
        return data;
    }

    private AppUser findActive(Long userId) {
        return userRepository.findById(userId)
                .filter(AppUser::isActive)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
    }
}
