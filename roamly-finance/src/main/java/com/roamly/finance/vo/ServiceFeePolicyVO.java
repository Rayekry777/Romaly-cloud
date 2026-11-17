package com.roamly.finance.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 当前门店软件服务费规则；金额公式沿用单体口径。 */
@Schema(name = "ServiceFeePolicyVO", description = "平台软件服务费规则")
public record ServiceFeePolicyVO(
        @Schema(type = "string", nullable = true) String ruleId,
        @Schema(type = "string", requiredMode = Schema.RequiredMode.REQUIRED) String shopId,
        int rateBps,
        String rateText,
        String formula,
        LocalDateTime effectiveFrom,
        LocalDateTime effectiveTo) {}
