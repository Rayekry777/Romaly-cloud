package com.roamly.api.trade;

import io.swagger.v3.oas.annotations.media.Schema;

/** trade按门店和自然日提供的核销金额最小权威汇总。 */
@Schema(description = "门店自然日核销权威汇总")
public record MerchantDailyRedemptionSummary(
        @Schema(description = "去重后的已核销券数", minimum = "0") long redeemedVoucherCount,
        @Schema(description = "累计核销次数", minimum = "0") long redemptionCount,
        @Schema(description = "商品售价合计，单位分") long saleAmount,
        @Schema(description = "商户补贴合计，单位分") long merchantSubsidyAmount,
        @Schema(description = "平台补贴合计，单位分") long platformSubsidyAmount,
        @Schema(description = "消费者实付合计，单位分") long customerPaidAmount,
        @Schema(description = "服务费合计，单位分") long serviceFeeAmount,
        @Schema(description = "预计收入合计，单位分") long estimatedIncomeAmount) {}
