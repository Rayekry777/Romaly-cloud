package com.roamly.discovery.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** Lightweight summary of one currently saleable voucher. */
@Schema(name = "ShopVoucherSummaryVO", description = "可售券轻量摘要，金额单位分；次卡价格为整张卡价格")
public record ShopVoucherSummaryView(String id, String title, String productType, Long payAmount,
        Long originalAmount, Integer totalUseCount, Integer soldCount) {}
