package com.__found.smart_library.domain.shelf.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;

public record FloorLayout(long id, String zone, int floorNo, long revision) {
    public record Snapshot(FloorLayout floor, List<ShelfResponse> shelves) {}

    public record Room(Long id, String zone, Integer floorNo, Long latestSessionId, Map<Long, Long> shelfSessions) {}

    public record Create(@NotBlank @Size(max = 30) String zone, @NotNull @PositiveOrZero Integer floorNo,
                         List<@NotNull @Valid Change> changes) {}

    public record Update(@NotBlank @Size(max = 30) String zone, @NotNull @PositiveOrZero Integer floorNo,
                         @NotNull @PositiveOrZero Long revision) {}

    public record Change(@Positive Long id, @NotBlank @Size(max = 50) String shelfCode,
                         @NotNull @Valid ShelfPlacementRequest placement) {}

    public record Save(@NotNull @PositiveOrZero Long revision,
                       @Size(max = 30) String zone, @PositiveOrZero Integer floorNo,
                       @NotNull List<@NotNull @Valid Change> changes) {}
}
