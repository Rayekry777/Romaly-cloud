package com.roamly.api.merchant;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 商户域权威会话摘要，不包含手机号、密码、Token、昵称或业务Entity。 */
@Schema(description = "商户最小权威会话")
public record MerchantAuthority(
        @Schema(type = "string", pattern = "^[1-9][0-9]*$", requiredMode = Schema.RequiredMode.REQUIRED)
                String id,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String role,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String status,
        @Schema(type = "string", pattern = "^[1-9][0-9]*$", nullable = true) String shopId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> permissions) {
    public MerchantAuthority {
        permissions = List.copyOf(permissions);
    }
}
