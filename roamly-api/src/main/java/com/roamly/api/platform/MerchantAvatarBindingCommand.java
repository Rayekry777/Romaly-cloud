package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 商户头像两段式绑定命令；跨服务只传账号和媒体字符串ID。 */
@Schema(description = "商户头像绑定命令")
public record MerchantAvatarBindingCommand(
        @NotBlank
        @Pattern(regexp = "[1-9]\\d*", message = "merchantAccountId必须是正整数字符串")
        @Schema(type = "string", requiredMode = Schema.RequiredMode.REQUIRED)
        String merchantAccountId,
        @NotBlank
        @Pattern(regexp = "[1-9]\\d*", message = "mediaId必须是正整数字符串")
        @Schema(type = "string", requiredMode = Schema.RequiredMode.REQUIRED)
        String mediaId,
        @Pattern(regexp = "[1-9]\\d*", message = "previousMediaId必须是正整数字符串")
        @Schema(type = "string")
        String previousMediaId) {}
