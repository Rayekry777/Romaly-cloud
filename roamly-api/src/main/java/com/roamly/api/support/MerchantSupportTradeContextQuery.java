package com.roamly.api.support;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 客服商户建单时向trade请求的最小关联资源集合。 */
@Schema(description = "客服商户建单所需的交易关联资源查询")
public record MerchantSupportTradeContextQuery(
        @NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}")
        @Schema(description = "权威门店字符串ID", example = "27") String shopId,
        @Pattern(regexp = "[1-9][0-9]{0,18}")
        @Schema(description = "可选订单字符串ID", example = "71") String orderId,
        @Pattern(regexp = "[1-9][0-9]{0,18}")
        @Schema(description = "可选用户券字符串ID", example = "81") String voucherId,
        @Pattern(regexp = "[1-9][0-9]{0,18}")
        @Schema(description = "可选核销记录字符串ID", example = "91") String redemptionId) {
}
