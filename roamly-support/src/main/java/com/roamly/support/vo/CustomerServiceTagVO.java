package com.roamly.support.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** 客服标签公开摘要。 */
@Schema(description = "客服标签")
public record CustomerServiceTagVO(
        @Schema(type = "string", pattern = "^[1-9][0-9]*$") String id,
        String code, String name, String color) {}
