package com.__found.smart_library.domain.disposal.dto;

import com.__found.smart_library.domain.disposal.entity.DisposalAction;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 조치 저장 요청. memo 는 선택이며 공백이면 비운다. */
public record DisposalDecisionRequest(@NotNull DisposalAction decision, @Size(max = 500) String memo) {
}
