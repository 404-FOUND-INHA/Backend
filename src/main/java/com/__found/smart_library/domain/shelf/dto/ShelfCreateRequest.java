package com.__found.smart_library.domain.shelf.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ShelfCreateRequest(
        @NotBlank @Size(max = 50) String shelfCode,
        @NotNull @Valid ShelfPlacementRequest placement
) {}
