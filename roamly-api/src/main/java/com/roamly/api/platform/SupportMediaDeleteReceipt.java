package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;

/** platform完成客服私有对象幂等删除后的回执。 */
@Schema(description = "客服私有对象删除回执")
public record SupportMediaDeleteReceipt(String objectKey, boolean deleted) {}
