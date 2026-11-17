package com.roamly.merchant.vo;

import com.roamly.merchant.enums.ShopStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/** 审核通过结果中的最小门店摘要。 */
@Schema(description="管理端门店摘要")
public record AdminShopSummaryVO(
    @Schema(type="string") String id,
    String name,
    ShopStatus status,
    String statusLabel,
    String address) {}
