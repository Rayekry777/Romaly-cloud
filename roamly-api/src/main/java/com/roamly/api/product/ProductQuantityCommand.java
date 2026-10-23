package com.roamly.api.product;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** 库存与销量内部命令的最小请求。 */
@Schema(description = "商品数量命令")
public record ProductQuantityCommand(
        @NotNull @Min(1) @Max(100) @Schema(example = "2") Integer quantity) {}
