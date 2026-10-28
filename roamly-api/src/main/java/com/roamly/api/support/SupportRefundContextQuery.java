package com.roamly.api.support;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 客服消费者建单时向finance请求的退款归属查询。 */
@Schema(description = "客服消费者建单所需的退款关联资源查询")
public record SupportRefundContextQuery(
        @NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}")
        @Schema(description = "消费者字符串ID", example = "7") String userId,
        @NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}")
        @Schema(description = "退款字符串ID", example = "101") String refundId) {
}
