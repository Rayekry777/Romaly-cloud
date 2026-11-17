package com.roamly.trade.result;

import io.swagger.v3.oas.annotations.media.Schema;

/** 请求字段校验失败详情。 */
@Schema(name = "FieldErrorDetail")
public record FieldErrorDetail(String field, String message) {}
