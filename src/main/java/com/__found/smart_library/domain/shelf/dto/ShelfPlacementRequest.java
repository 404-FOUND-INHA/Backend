package com.__found.smart_library.domain.shelf.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

public record ShelfPlacementRequest(
        @NotBlank @Size(max = 30) String zone,
        @NotNull @PositiveOrZero Integer floorNo,
        @NotNull @Digits(integer = 8, fraction = 2) BigDecimal mapX,
        @NotNull @Digits(integer = 8, fraction = 2) BigDecimal mapY,
        @NotNull @Positive @Digits(integer = 6, fraction = 2) BigDecimal widthCm,
        @NotNull @Positive @Digits(integer = 6, fraction = 2) BigDecimal depthCm,
        @NotNull @DecimalMin("0") @DecimalMax("360") @Digits(integer = 3, fraction = 2) BigDecimal rotationDegree
) {}
