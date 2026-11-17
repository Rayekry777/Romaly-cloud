package com.roamly.finance.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** 管理端服务费规则更新请求；费率单位为基点。 */
public record CommissionRuleUpdateDTO(
        @NotNull @Min(0) @Max(10_000) Integer rateBps,
        @NotNull @Min(0) Integer version) {}
