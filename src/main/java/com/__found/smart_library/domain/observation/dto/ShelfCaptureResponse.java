package com.__found.smart_library.domain.observation.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 원본 JPEG 좌상단 기준 픽셀 좌표. 현재 검토 상태는 observationId로 관측 목록과 연결한다. */
public record ShelfCaptureResponse(int width, int height, List<Spine> spines) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Spine(long observationId, Bounds bbox,
                        @JsonInclude(JsonInclude.Include.NON_NULL) List<List<Integer>> polygon) {}

    public record Bounds(int left, int top, int right, int bottom) {}
}
