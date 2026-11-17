package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** support读取或删除已登记客服对象时发送的受限对象键。 */
@Schema(description = "客服私有对象命令")
public record SupportMediaObjectCommand(
        @NotBlank @Pattern(regexp = "customer-service/[1-9][0-9]*/[1-9][0-9]*\\.(jpg|png|webp)")
        String objectKey) {}
