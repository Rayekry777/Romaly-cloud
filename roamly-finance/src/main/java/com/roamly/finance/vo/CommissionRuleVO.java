package com.roamly.finance.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 平台默认或门店覆盖的软件服务费规则。 */
@Schema(name = "CommissionRuleVO", description = "软件服务费规则")
public record CommissionRuleVO(
        @Schema(type = "string") String id,
        @Schema(type = "string") String shopId,
        Integer rateBps,
        LocalDateTime effectiveFrom,
        LocalDateTime effectiveTo,
        Integer version) {}
