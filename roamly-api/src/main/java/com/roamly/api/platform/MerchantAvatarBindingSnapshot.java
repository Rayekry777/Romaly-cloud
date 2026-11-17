package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;

/** platform返回给merchant的头像绑定最小快照。 */
@Schema(description = "商户头像绑定快照")
public record MerchantAvatarBindingSnapshot(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) BusinessMediaSummary avatar,
        @Schema(type = "string") String previousMediaId) {}
