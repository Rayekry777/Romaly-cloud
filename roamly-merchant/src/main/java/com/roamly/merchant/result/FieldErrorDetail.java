package com.roamly.merchant.result;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "字段校验错误")
public record FieldErrorDetail(String field, String message) {}
