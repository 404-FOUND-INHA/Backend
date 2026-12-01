package com.__found.smart_library.domain.misplacement.controller;

import com.__found.smart_library.domain.misplacement.dto.MisplacementDecisionRequest;
import com.__found.smart_library.domain.misplacement.dto.MisplacementDecisionResponse;
import com.__found.smart_library.domain.misplacement.service.MisplacementDecisionService;
import com.__found.smart_library.global.response.ApiResponse;
import com.__found.smart_library.global.security.AuthClaims;
import jakarta.validation.Valid;
import java.util.List;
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

/**
 * 오배치 도서 조치(1차 사서 조치). 조회는 로그인한 사용자라면 누구나, 저장은 사서만 할 수 있다.
 * 저장은 REVIEW 회차에서만 되고, 확정된 회차는 조회만 된다. 도서 위치는 회차 확정 때 반영된다.
 */
@RestController
@RequestMapping("/api/scan-sessions/{sessionId}")
@RequiredArgsConstructor
public class MisplacementDecisionController {

    private final MisplacementDecisionService service;

    /** 회차의 오배치 조치 목록(무효 포함, effective 로 구분). shelfId 를 주면 그 서가에서 발견한 관측만. 페이지 없이 전체를 돌려준다. */
    @GetMapping("/misplacement-decisions")
    public ApiResponse<List<MisplacementDecisionResponse>> list(
            @PathVariable Long sessionId, @RequestParam(required = false) Long shelfId) {
        return ApiResponse.ok(service.list(sessionId, shelfId));
    }

    /** 관측의 오배치 조치. 아직 조치하지 않았으면 data 가 null 이다. */
    @GetMapping("/observations/{observationId}/misplacement-decision")
    public ApiResponse<MisplacementDecisionResponse> get(@PathVariable Long sessionId,
                                                         @PathVariable Long observationId) {
        return ApiResponse.ok(service.get(sessionId, observationId));
    }

    /** 오배치 조치 저장(사서). REVIEW 회차의 오배치 관측에만 저장할 수 있고, 다시 저장하면 바뀐다. 도서는 바꾸지 않는다. */
    @PutMapping("/observations/{observationId}/misplacement-decision")
    @PreAuthorize("hasRole('LIBRARIAN')")
    public ApiResponse<MisplacementDecisionResponse> decide(
            @AuthenticationPrincipal Jwt jwt, @PathVariable Long sessionId, @PathVariable Long observationId,
            @Valid @RequestBody MisplacementDecisionRequest request) {
        return ApiResponse.ok(service.decide(sessionId, observationId, request, AuthClaims.userId(jwt)));
    }
}
