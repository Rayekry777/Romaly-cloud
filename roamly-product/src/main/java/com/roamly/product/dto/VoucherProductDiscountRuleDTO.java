package com.roamly.product.dto;

import jakarta.validation.constraints.Size;

/** 折扣券结构化权益规则。 */
public record VoucherProductDiscountRuleDTO(
        @Size(max = 80) String discountText,
        @Size(max = 255) String applicableScope,
        @Size(max = 120) String usagePeriodText,
        @Size(max = 500) String description) {}
