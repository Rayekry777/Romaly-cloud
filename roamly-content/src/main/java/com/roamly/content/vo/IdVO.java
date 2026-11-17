package com.roamly.content.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** 对外返回避免JavaScript精度损失的字符串ID。 */
@Schema(name = "IdVO", description = "新建资源标识")
public record IdVO(
        @Schema(type = "string", pattern = "^[1-9]\\d*$", requiredMode = Schema.RequiredMode.REQUIRED)
        String id) {}
