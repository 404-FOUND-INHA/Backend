package com.__found.smart_library.domain.evaluation.run;

import com.__found.smart_library.global.response.ApiResponse;
import com.__found.smart_library.global.security.AuthClaims;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 회차 가치평가 상태 조회와 재시도. 평가는 회차 확정 후 자동으로 시작되므로 별도 시작 버튼은 없다. */
@RestController
@RequestMapping("/api/scan-sessions/{sessionId}")
@RequiredArgsConstructor
public class EvaluationRunController {

    private final EvaluationRunService runService;

    /** 가치평가 진행 상태(로그인). 조회만 하고 외부 호출은 하지 않는다. */
    @GetMapping("/evaluation-status")
    public ApiResponse<EvaluationStatusResponse> status(@PathVariable Long sessionId) {
        return ApiResponse.ok(runService.getStatus(sessionId));
    }

    /**
     * 가치평가 재시도(사서 전용). 실패·일부 실패한 평가를 다시 실행하거나, 자동 평가 도입 이전에 확정된 회차를 처음
     * 평가한다. 바로 202 로 응답하고 진행은 evaluation-status 로 확인한다.
     */
    @PostMapping("/evaluations/retry")
    @PreAuthorize("hasRole('LIBRARIAN')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<EvaluationStatusResponse> retry(@PathVariable Long sessionId,
                                                       @AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.ok(runService.retry(sessionId, AuthClaims.userId(jwt)));
    }
}
