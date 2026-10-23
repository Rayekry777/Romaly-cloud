package com.roamly.api.platform;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 将源商品的私有媒体复制为目标商品独立对象的内部命令。 */
public record VoucherMediaCopyCommand(
        @NotBlank @Pattern(regexp = "^[1-9][0-9]*$") String sourceProductId,
        @NotBlank @Pattern(regexp = "^[1-9][0-9]*$") String targetProductId,
        @NotBlank @Pattern(regexp = "^[1-9][0-9]*$") String merchantAccountId,
        @Pattern(regexp = "^[1-9][0-9]*$") String sourceCoverMediaId,
        @Size(max = 9) List<@Pattern(regexp = "^[1-9][0-9]*$") String> sourceDetailMediaIds,
        @NotBlank @Size(max = 128) String operationId) {
    public VoucherMediaCopyCommand {
        sourceDetailMediaIds = sourceDetailMediaIds == null ? List.of() : List.copyOf(sourceDetailMediaIds);
    }
}
