package com.roamly.product.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

/** 次卡结构化权益规则。 */
public record VoucherProductMultiUseRuleDTO(
        @Min(1) @Max(100) Integer totalUseCount,
        @Size(max = 16) String useUnit,
        @Size(max = 500) String description) {}
