package com.roamly.finance.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 商户代申请退款，公开业务ID保持字符串，说明与数据库列上限一致。 */
public record MerchantRefundDTO(
        @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String orderId,
        @NotNull @Size(min = 1, max = 50)
        List<@NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String> voucherIds,
        @NotBlank @Size(max = 64) String reasonCode,
        @Size(max = 100) String description) {}
