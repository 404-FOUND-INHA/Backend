package com.__found.smart_library.domain.auth.dto;

import com.__found.smart_library.domain.user.entity.UserRole;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record SignupRequest(
        @NotBlank @Email @Size(max = 255) String email,
        @NotBlank @Size(min = 8, max = 64) String password,
        @NotBlank @Size(max = 50) String name,
        /** 신청 역할. 생략하면 STUDENT_WORKER. LIBRARIAN 이면 근로생으로 가입하고 사서 권한 승인을 기다린다. */
        UserRole requestedRole,
        /** 담당 자료실. 생략·공백이면 지정하지 않는다. 사용 중 서가가 있는 자료실만 허용한다. */
        @Size(max = 30) String zone
) {
}
