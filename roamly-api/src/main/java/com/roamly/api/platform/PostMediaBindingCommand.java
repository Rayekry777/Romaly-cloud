package com.roamly.api.platform;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 准备完整动态媒体目标集合的内部命令。 */
public record PostMediaBindingCommand(
        @NotBlank @Pattern(regexp = "^[1-9][0-9]*$") String postId,
        @NotBlank @Pattern(regexp = "^[1-9][0-9]*$") String ownerUserId,
        @Size(max = 9) List<@Pattern(regexp = "^[1-9][0-9]*$") String> mediaIds,
        @NotBlank @Size(max = 128) String operationId) {
    public PostMediaBindingCommand {
        mediaIds = mediaIds == null ? List.of() : List.copyOf(mediaIds);
    }
}
