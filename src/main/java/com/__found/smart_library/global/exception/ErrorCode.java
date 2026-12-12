package com.__found.smart_library.global.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 서비스 전역 에러 코드. 도메인별 코드는 접두어(USER_, BOOK_ ...)를 붙여 추가한다.
 */
@Getter
@RequiredArgsConstructor
public enum ErrorCode {

    // Common
    INVALID_INPUT(HttpStatus.BAD_REQUEST, "COMMON_001", "잘못된 입력입니다."),
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "COMMON_007", "지원하지 않는 요청 형식입니다."),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "COMMON_002", "지원하지 않는 HTTP 메서드입니다."),
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "COMMON_003", "요청한 리소스를 찾을 수 없습니다."),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "COMMON_004", "인증이 필요합니다."),
    FORBIDDEN(HttpStatus.FORBIDDEN, "COMMON_005", "접근 권한이 없습니다."),
    CONCURRENT_UPDATE(HttpStatus.CONFLICT, "COMMON_006", "다른 요청이 먼저 수정했습니다. 다시 조회한 뒤 시도해 주세요."),
    INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "COMMON_999", "서버 내부 오류가 발생했습니다."),

    // Auth / User
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "AUTH_001", "이메일 또는 비밀번호가 올바르지 않습니다."),
    INVALID_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "AUTH_002", "유효하지 않거나 만료된 Refresh Token입니다."),
    EMAIL_DUPLICATED(HttpStatus.CONFLICT, "USER_001", "이미 가입된 이메일입니다."),
    USER_NOT_FOUND(HttpStatus.NOT_FOUND, "USER_002", "사용자를 찾을 수 없습니다."),
    LIBRARIAN_REQUEST_NOT_PENDING(HttpStatus.CONFLICT, "USER_003", "승인을 기다리는 사서 권한 신청이 없습니다."),
    ZONE_NOT_FOUND(HttpStatus.BAD_REQUEST, "USER_004", "사용 중인 서가가 없는 자료실입니다."),

    // Shelf
    FLOOR_DUPLICATED(HttpStatus.CONFLICT, "FLOOR_001", "같은 층에 같은 이름의 자료실이 이미 있습니다."),
    FLOOR_NOT_FOUND(HttpStatus.NOT_FOUND, "FLOOR_002", "등록된 자료실을 찾을 수 없습니다."),
    SHELF_NOT_FOUND(HttpStatus.NOT_FOUND, "SHELF_001", "서가를 찾을 수 없습니다."),
    SHELF_CODE_DUPLICATED(HttpStatus.CONFLICT, "SHELF_003", "이미 등록된 서가 코드입니다."),
    SHELF_MARKER_DUPLICATED(HttpStatus.CONFLICT, "SHELF_002", "이미 사용 중인 마커 ID입니다."),

    // Book
    BOOK_NOT_FOUND(HttpStatus.NOT_FOUND, "BOOK_001", "도서를 찾을 수 없습니다."),
    BOOK_REGISTRATION_NO_DUPLICATED(HttpStatus.CONFLICT, "BOOK_002", "이미 등록된 도서 등록번호입니다."),

    // Scan (장서점검)
    SCAN_SESSION_NOT_FOUND(HttpStatus.NOT_FOUND, "SCAN_001", "장서점검 회차를 찾을 수 없습니다."),
    SCAN_SESSION_ALREADY_OPEN(HttpStatus.CONFLICT, "SCAN_002", "해당 자료실에 완료되지 않은 점검 회차가 있습니다."),
    SCAN_NO_ACTIVE_SHELF(HttpStatus.BAD_REQUEST, "SCAN_003", "점검할 수 있는 서가가 없는 자료실입니다."),
    SCAN_PARSER_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "SCAN_004", "청구기호 파서를 사용할 수 없어 분석할 수 없습니다."),
    SCAN_RESULT_CONFLICT(HttpStatus.CONFLICT, "SCAN_005", "이미 수신된 결과와 다른 결과입니다. 수신된 결과는 교체할 수 없습니다."),
    SCAN_RESULT_NOT_RECEIVABLE(HttpStatus.CONFLICT, "SCAN_006", "결과를 수신할 수 없는 회차 상태입니다."),
    SCAN_SHELF_NOT_IN_SESSION(HttpStatus.NOT_FOUND, "SCAN_007", "해당 회차의 점검 대상 서가가 아닙니다."),
    SCAN_OBSERVATION_NOT_FOUND(HttpStatus.NOT_FOUND, "SCAN_008", "해당 회차의 관측 도서를 찾을 수 없습니다."),
    SCAN_SESSION_NOT_FINALIZABLE(HttpStatus.CONFLICT, "SCAN_009", "확정할 수 있는 회차 상태가 아닙니다."),
    SCAN_REVIEW_INCOMPLETE(HttpStatus.CONFLICT, "SCAN_010", "검토가 끝나지 않은 관측이 있어 확정할 수 없습니다."),
    SCAN_SESSION_NOT_DELETABLE(HttpStatus.CONFLICT, "SCAN_011", "확정된 회차는 삭제할 수 없습니다."),
    SCAN_SESSION_HAS_DEPENDENT_RESULTS(HttpStatus.CONFLICT, "SCAN_012",
            "확정되지 않은 회차에 있어서는 안 되는 결과 데이터(소재불명 후보·평가 결과)가 있어 삭제할 수 없습니다."),
    SCAN_MISPLACEMENT_INCOMPLETE(HttpStatus.CONFLICT, "SCAN_013", "정상 배치 서가로 이동 완료되지 않은 오배치 도서가 있어 확정할 수 없습니다."),
    SCAN_PHOTO_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "SCAN_014", "촬영 이미지가 크기 제한을 초과했습니다."),

    // Review (사서 검토)
    REVIEW_NOT_FOUND(HttpStatus.NOT_FOUND, "REVIEW_001", "검토 기록을 찾을 수 없습니다."),
    REVIEW_SESSION_NOT_OPEN(HttpStatus.CONFLICT, "REVIEW_002", "검토할 수 있는 회차 상태가 아닙니다."),
    REVIEW_NOT_REQUIRED(HttpStatus.CONFLICT, "REVIEW_003", "사서 검토가 필요한 관측이 아닙니다."),
    REVIEW_BOOK_ALREADY_ASSIGNED(HttpStatus.CONFLICT, "REVIEW_004", "같은 회차에서 이미 다른 관측에 확정된 도서입니다."),

    // Missing (소재불명 후보)
    MISSING_CANDIDATE_NOT_FOUND(HttpStatus.NOT_FOUND, "MISSING_001", "소재불명 후보를 찾을 수 없습니다."),
    MISSING_BOOK_NO_EXPECTED_SHELF(HttpStatus.CONFLICT, "MISSING_002", "정상 배치 서가가 없는 도서라 정상 배치 처리할 수 없습니다."),
    MISSING_EXPECTED_SHELF_CHANGED(HttpStatus.CONFLICT, "MISSING_003", "후보가 만들어진 뒤 도서의 정상 배치 서가가 바뀌었습니다. 목록을 다시 조회해 주세요."),
    MISSING_BOOK_NOT_RESTORABLE(HttpStatus.CONFLICT, "MISSING_004", "제적·대출 중·분실 처리된 도서는 정상 배치 처리할 수 없습니다."),
    MISSING_CANDIDATE_OUTDATED(HttpStatus.CONFLICT, "MISSING_005", "더 최근 점검에서 해당 서가가 다시 확인되어 과거 회차의 후보로는 도서를 바꿀 수 없습니다."),

    // Evaluation (도서 평가)
    EVALUATION_INVALID_WEIGHTS(HttpStatus.BAD_REQUEST, "EVAL_001", "평가 가중치 설정이 올바르지 않습니다."),
    JEV_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "EVAL_002", "JEV 평가 설정(API Key)이 되어 있지 않습니다."),
    JEV_SESSION_NOT_COMPLETED(HttpStatus.CONFLICT, "EVAL_003", "점검이 확정된 회차만 JEV 평가를 요청할 수 있습니다."),
    JEV_EVALUATION_IN_PROGRESS(HttpStatus.CONFLICT, "EVAL_004", "이 회차의 JEV 평가가 이미 진행 중입니다. 끝난 뒤 다시 요청해 주세요."),
    EVALUATION_SESSION_NOT_COMPLETED(HttpStatus.CONFLICT, "EVAL_005", "점검이 확정된 회차만 종합 평가를 실행할 수 있습니다."),
    EVALUATION_NOT_FOUND(HttpStatus.NOT_FOUND, "EVAL_006", "종합 평가 결과를 찾을 수 없습니다. 종합 평가를 먼저 실행해 주세요."),
    EVALUATION_RUN_IN_PROGRESS(HttpStatus.CONFLICT, "EVAL_007", "이 회차의 가치평가가 이미 진행 중입니다. 끝난 뒤 다시 요청해 주세요."),
    EVALUATION_ALREADY_COMPLETED(HttpStatus.CONFLICT, "EVAL_008", "이 회차의 가치평가는 이미 완료되었습니다."),
    EVALUATION_LOCKED_BY_DISPOSAL(HttpStatus.CONFLICT, "EVAL_009", "폐기 조치가 저장된 회차는 평가를 다시 실행할 수 없습니다."),

    // Disposal (폐기 조치)
    DISPOSAL_NOT_CANDIDATE(HttpStatus.CONFLICT, "DISPOSAL_001", "폐기 검토 후보에만 조치를 저장할 수 있습니다."),
    DISPOSAL_EVALUATION_NOT_COMPLETED(HttpStatus.CONFLICT, "DISPOSAL_002", "가치평가가 완료된 회차에서만 폐기 조치를 저장할 수 있습니다."),

    // Misplacement (오배치 조치)
    MISPLACEMENT_SESSION_NOT_OPEN(HttpStatus.CONFLICT, "MISPLACE_001", "검토 중(REVIEW)인 회차에서만 오배치 조치를 저장할 수 있습니다."),
    MISPLACEMENT_NOT_TARGET(HttpStatus.CONFLICT, "MISPLACE_002", "오배치로 판정된 관측에만 조치를 저장할 수 있습니다."),
    MISPLACEMENT_NO_EXPECTED_SHELF(HttpStatus.CONFLICT, "MISPLACE_003", "정상 배치 서가가 지정되지 않은 도서라 이동 완료로 저장할 수 없습니다.");

    private final HttpStatus status;
    private final String code;
    private final String message;
}
