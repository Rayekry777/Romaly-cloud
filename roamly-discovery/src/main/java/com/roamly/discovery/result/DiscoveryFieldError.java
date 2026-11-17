package com.roamly.discovery.result;

import io.swagger.v3.oas.annotations.media.Schema;

/** One request-parameter validation failure. */
@Schema(description = "字段校验错误")
public record DiscoveryFieldError(String field, String message) {}
