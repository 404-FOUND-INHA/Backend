package com.__found.smart_library.domain.user.controller;

import com.__found.smart_library.domain.user.dto.LibrarianRequestReviewRequest;
import com.__found.smart_library.domain.user.dto.UserResponse;
import com.__found.smart_library.domain.user.service.UserService;
import com.__found.smart_library.global.response.ApiResponse;
import com.__found.smart_library.global.security.AuthClaims;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;

    @GetMapping("/me")
    public ApiResponse<UserResponse> me(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.ok(userService.getMe(AuthClaims.userId(jwt)));
    }

    /** 승인을 기다리는 사서 권한 신청 목록(사서 전용). */
    @GetMapping("/librarian-requests")
    @PreAuthorize("hasRole('LIBRARIAN')")
    public ApiResponse<List<UserResponse>> librarianRequests() {
        return ApiResponse.ok(userService.pendingLibrarianRequests());
    }

    /** 사서 권한 신청 승인·반려(사서 전용). */
    @PutMapping("/{userId}/librarian-request")
    @PreAuthorize("hasRole('LIBRARIAN')")
    public ApiResponse<UserResponse> reviewLibrarianRequest(
            @AuthenticationPrincipal Jwt jwt, @PathVariable Long userId,
            @Valid @RequestBody LibrarianRequestReviewRequest request) {
        return ApiResponse.ok(userService.reviewLibrarianRequest(userId, request.decision(), AuthClaims.userId(jwt)));
    }

    @DeleteMapping("/me")
    public ApiResponse<Void> withdraw(@AuthenticationPrincipal Jwt jwt) {
        userService.withdraw(AuthClaims.userId(jwt));
        return ApiResponse.ok();
    }
}
