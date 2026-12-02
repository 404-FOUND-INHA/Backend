package com.__found.smart_library.domain.book.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public record BookBatchCreateRequest(@NotEmpty List<@NotNull @Valid BookCreateRequest> books) {
}
