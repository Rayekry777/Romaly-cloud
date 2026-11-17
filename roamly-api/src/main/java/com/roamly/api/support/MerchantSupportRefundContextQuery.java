package com.roamly.api.support;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 客服商户建单时向finance请求的退款归属查询。 */
@Schema(description = "客服商户建单所需的退款关联资源查询")
public record MerchantSupportRefundContextQuery(
        @NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}")
        @Schema(description = "权威门店字符串ID", example = "27") String shopId,
        @NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}")
        @Schema(description = "退款字符串ID", example = "101") String refundId) {
}
