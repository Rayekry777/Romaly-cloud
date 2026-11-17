package com.roamly.finance.result;

import io.swagger.v3.oas.annotations.media.Schema;

/** 资金服务请求字段校验错误。 */
@Schema(name = "FinanceFieldError")
public record FinanceFieldError(String field, String message) {}
