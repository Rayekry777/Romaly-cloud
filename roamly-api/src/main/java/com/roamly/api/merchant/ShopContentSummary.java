package com.roamly.api.merchant;

import io.swagger.v3.oas.annotations.media.Schema;

/** content动态详情所需的最小门店摘要。 */
@Schema(description = "动态关联门店摘要")
public record ShopContentSummary(
        @Schema(type = "string", requiredMode = Schema.RequiredMode.REQUIRED) String id,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
        @Schema(type = "string") String typeId,
        @Schema(description = "门店图片字段的首个非空地址") String cover,
        String address,
        @Schema(minimum = "0", maximum = "50", requiredMode = Schema.RequiredMode.REQUIRED) int score) {}
