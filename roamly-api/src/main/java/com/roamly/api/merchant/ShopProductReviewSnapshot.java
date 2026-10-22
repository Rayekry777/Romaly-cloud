package com.roamly.api.merchant;

import io.swagger.v3.oas.annotations.media.Schema;

/** product管理端审核展示所需的门店与主账号最小权威快照。 */
@Schema(description = "商品审核展示所需的门店和商户主账号快照")
public record ShopProductReviewSnapshot(
        @Schema(type = "string", requiredMode = Schema.RequiredMode.REQUIRED) String id,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
        @Schema(type = "string") String typeId,
        String cover,
        String address,
        @Schema(minimum = "0", maximum = "50", requiredMode = Schema.RequiredMode.REQUIRED) int score,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String status,
        @Schema(type = "string") String merchantAccountId,
        String merchantName) {}
