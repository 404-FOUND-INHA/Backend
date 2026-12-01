package com.__found.smart_library.domain.misplacement.dto;

import com.__found.smart_library.domain.misplacement.entity.MisplacementAction;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 오배치 조치 저장 요청. memo 는 선택이며 공백이면 비운다. */
public record MisplacementDecisionRequest(@NotNull MisplacementAction decision, @Size(max = 500) String memo) {
}
