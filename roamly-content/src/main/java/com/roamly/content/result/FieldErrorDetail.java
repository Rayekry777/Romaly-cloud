package com.roamly.content.result;

import io.swagger.v3.oas.annotations.media.Schema;

/** A validation error tied to one request field. */
@Schema(name = "FieldErrorDetail")
public record FieldErrorDetail(String field, String message) {}
