package com.roamly.api.merchant;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 商户域权威会话摘要，不包含手机号、密码、Token或业务Entity。 */
@Schema(description = "商户最小权威会话")
public record MerchantAuthority(
        @Schema(type = "string", pattern = "^[1-9][0-9]*$", requiredMode = Schema.RequiredMode.REQUIRED)
                String id,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String role,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String status,
        @Schema(type = "string", pattern = "^[1-9][0-9]*$", nullable = true) String shopId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> permissions,
        @Schema(nullable = true) String operatorName,
        @Schema(nullable = true) String shopName,
        @Schema(nullable = true) String disabledSource,
        @Schema(nullable = true, description = "门店状态；绑定门店缺失时为MISSING")
                String shopStatus) {
    public MerchantAuthority {
        permissions = List.copyOf(permissions);
    }

    /** 兼容不需要核销展示快照的既有内部调用。 */
    public MerchantAuthority(String id, String role, String status, String shopId,
            List<String> permissions) {
        this(id, role, status, shopId, permissions, null, null, null, null);
    }

    /** 兼容尚未读取门店经营状态的既有内部调用。 */
    public MerchantAuthority(String id, String role, String status, String shopId,
            List<String> permissions, String operatorName, String shopName) {
        this(id, role, status, shopId, permissions,
                operatorName, shopName, null, null);
    }
}
