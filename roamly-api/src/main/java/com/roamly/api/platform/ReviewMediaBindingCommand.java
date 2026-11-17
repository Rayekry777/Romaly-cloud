package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.HashSet;
import java.util.List;

/** 点评媒体准备命令；点评ID由merchant在写本地事务前预分配。 */
@Schema(description = "点评媒体准备命令")
public record ReviewMediaBindingCommand(
        @NotBlank @Pattern(regexp = "^[1-9][0-9]*$")
        @Schema(type = "string", requiredMode = Schema.RequiredMode.REQUIRED) String reviewId,
        @NotBlank @Pattern(regexp = "^[1-9][0-9]*$")
        @Schema(type = "string", requiredMode = Schema.RequiredMode.REQUIRED) String ownerUserId,
        @Size(max = 9)
        @Schema(description = "完整目标媒体ID，顺序由merchant关系表保存")
        List<@NotBlank @Pattern(regexp = "^[1-9][0-9]*$") String> mediaIds,
        @NotBlank @Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$")
        @Schema(description = "跨准备、提交和回滚保持不变的操作ID") String operationId) {
    public ReviewMediaBindingCommand {
        mediaIds = mediaIds == null ? List.of() : List.copyOf(mediaIds);
        if (new HashSet<>(mediaIds).size() != mediaIds.size()) {
            throw new IllegalArgumentException("点评媒体ID不能重复");
        }
    }
}
