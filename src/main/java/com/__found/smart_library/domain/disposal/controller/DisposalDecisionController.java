package com.__found.smart_library.domain.disposal.controller;

import com.__found.smart_library.domain.disposal.dto.DisposalDecisionRequest;
import com.__found.smart_library.domain.disposal.dto.DisposalDecisionResponse;
import com.__found.smart_library.domain.disposal.entity.DisposalAction;
import com.__found.smart_library.domain.disposal.service.DisposalDecisionService;
import com.__found.smart_library.global.response.ApiResponse;
import com.__found.smart_library.global.response.PageResponse;
import com.__found.smart_library.global.security.AuthClaims;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class DisposalDecisionController {

    private final DisposalDecisionService service;

    /** 폐기 조치 목록(로그인). decision·zone 생략=전체, page 는 0부터, size 는 1~100. 최근 조치 순. */
    @GetMapping("/disposal-decisions")
    public ApiResponse<PageResponse<DisposalDecisionResponse>> list(
            @RequestParam(required = false) DisposalAction decision,
            @RequestParam(required = false) String zone,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(service.list(decision, zone, page, size));
    }

    /** 조치 전이면 decision은 null이다. 저장 직전 변경 확인에도 같은 평가 ID를 사용한다. */
    public record CurrentDecision(DisposalDecisionResponse decision) {}

    @GetMapping("/evaluations/{evaluationId}/disposal-decision")
    public ApiResponse<CurrentDecision> current(@PathVariable Long evaluationId) {
        return ApiResponse.ok(new CurrentDecision(service.current(evaluationId)));
    }

    /** 폐기 검토 후보(종합 평가 ID)에 조치 저장(사서). 다시 저장하면 바뀐다. */
    @PutMapping("/evaluations/{evaluationId}/disposal-decision")
    @PreAuthorize("hasRole('LIBRARIAN')")
    public ApiResponse<DisposalDecisionResponse> decide(
            @AuthenticationPrincipal Jwt jwt, @PathVariable Long evaluationId,
            @Valid @RequestBody DisposalDecisionRequest request) {
        return ApiResponse.ok(service.decide(evaluationId, request, AuthClaims.userId(jwt)));
    }
}
