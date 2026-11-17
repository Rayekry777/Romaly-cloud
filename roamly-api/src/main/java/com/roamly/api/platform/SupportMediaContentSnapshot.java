package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;

/** platform读取客服私有对象后返回的正文和权威类型。 */
@Schema(description = "客服私有对象内容")
public record SupportMediaContentSnapshot(String contentType, String contentBase64) {}
