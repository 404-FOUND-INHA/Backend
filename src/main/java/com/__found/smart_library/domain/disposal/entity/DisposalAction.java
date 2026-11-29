package com.__found.smart_library.domain.disposal.entity;

/** 폐기 검토 후보에 대한 사서의 조치. */
public enum DisposalAction {
    /** 폐기 대상으로 선정(폐기 확정) */
    DISPOSE,
    /** 유지(폐기 대상 제외) */
    KEEP,
    /** 조치 보류(재검토) */
    HOLD
}
