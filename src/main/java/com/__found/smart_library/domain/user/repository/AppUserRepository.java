package com.__found.smart_library.domain.user.repository;

import com.__found.smart_library.domain.user.entity.AppUser;
import com.__found.smart_library.domain.user.entity.LibrarianRequestStatus;
import com.__found.smart_library.domain.user.entity.UserStatus;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {

    Optional<AppUser> findByEmail(String email);

    boolean existsByIdAndStatus(Long id, UserStatus status);

    boolean existsByEmail(String email);

    /** 승인을 기다리는 사서 권한 신청. 먼저 신청한 순, 같으면 사용자 ID 순이다. */
    List<AppUser> findByStatusAndLibrarianRequestStatusOrderByLibrarianRequestedAtAscIdAsc(
            UserStatus status, LibrarianRequestStatus librarianRequestStatus);
}
