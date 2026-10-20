package com.roamly.api.merchant;

import io.swagger.v3.oas.annotations.media.Schema;

/** merchant权威解析后的动态地域与门店快照。 */
@Schema(description = "动态发布位置快照")
public record PostPlacementSnapshot(
        @Schema(type = "string") String shopId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String cityCode,
        String districtCode,
        String locationLabel) {}
