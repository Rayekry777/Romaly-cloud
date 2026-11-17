package com.roamly.finance.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 结算批次公开视图，金额单位为分。 */
@Schema(description = "T+1结算批次")
public record SettlementBatchVO(
        @Schema(description = "结算批次ID") String id,
        @Schema(description = "门店ID") String shopId,
        @Schema(description = "结算日期") LocalDate settlementDate,
        @Schema(description = "PROCESSING、SUCCEEDED或FAILED") String status,
        @Schema(description = "结算总金额，单位分") Long totalAmount,
        @Schema(description = "最近失败原因") String failureReason,
        @Schema(description = "最近处理完成时间") LocalDateTime processedTime) {}
