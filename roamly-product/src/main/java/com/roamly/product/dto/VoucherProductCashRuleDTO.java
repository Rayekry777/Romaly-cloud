package com.roamly.product.dto;

import jakarta.validation.constraints.Size;

/** 代金券结构化权益规则。 */
public record VoucherProductCashRuleDTO(Long faceValueAmount, Long minimumSpendAmount,
        @Size(max = 500) String description) {}
