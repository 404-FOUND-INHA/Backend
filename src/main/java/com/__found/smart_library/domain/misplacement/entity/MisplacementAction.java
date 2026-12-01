package com.__found.smart_library.domain.misplacement.entity;

/** 오배치 관측에 대한 사서의 조치. misplacement_decision.decision 에 이름으로 저장된다. */
public enum MisplacementAction {
    /** 정상 배치 서가로 옮겼다. 도서의 현재 서가(current_shelf)를 정상 배치 서가로 바꾼다. */
    RELOCATED,
    /** 오배치가 아니었다(판정 오류). 도서 정보는 바꾸지 않는다. */
    FALSE_DETECTION,
    /** 조치 보류. 도서 정보는 바꾸지 않는다. */
    HOLD
}
