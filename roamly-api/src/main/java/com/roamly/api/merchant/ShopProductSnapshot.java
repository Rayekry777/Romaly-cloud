package com.roamly.api.merchant;

import io.swagger.v3.oas.annotations.media.Schema;

/** product公开查询所需的最小门店权威快照。 */
@Schema(description = "商品展示所需的门店权威快照")
public record ShopProductSnapshot(
        @Schema(type = "string", requiredMode = Schema.RequiredMode.REQUIRED) String id,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
        @Schema(type = "string") String typeId,
        String cover,
        String address,
        @Schema(minimum = "0", maximum = "50", requiredMode = Schema.RequiredMode.REQUIRED) int score,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String status) {}
