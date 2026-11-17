package com.roamly.support.result;

import io.swagger.v3.oas.annotations.media.Schema;

/** 参数校验失败字段。 */
@Schema(description = "参数校验失败字段")
public record SupportFieldError(String field, String message) {}
