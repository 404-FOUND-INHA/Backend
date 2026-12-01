package com.__found.smart_library.domain.shelf.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;

public record FloorLayout(long id, String zone, int floorNo, long revision) {
    public record Snapshot(FloorLayout floor, List<ShelfResponse> shelves) {}

    public record Create(@NotBlank @Size(max = 30) String zone, @NotNull @PositiveOrZero Integer floorNo) {}

    public record Update(@NotBlank @Size(max = 30) String zone, @NotNull @PositiveOrZero Integer floorNo,
                         @NotNull @PositiveOrZero Long revision) {}

    public record Change(@Positive Long id, @NotBlank @Size(max = 50) String shelfCode,
                         @NotNull @Valid ShelfPlacementRequest placement) {}

    public record Save(@NotNull @PositiveOrZero Long revision,
                       @NotEmpty List<@NotNull @Valid Change> changes) {}
}
