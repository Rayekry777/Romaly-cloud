package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** product读取券媒体摘要时提交的最小、有序引用集合。 */
@Schema(description = "团购商品媒体摘要查询")
public record VoucherMediaQuery(
        @Pattern(regexp = "[1-9][0-9]{0,18}")
        @Schema(type = "string", nullable = true) String coverMediaId,
        @Size(max = 9) List<@Pattern(regexp = "[1-9][0-9]{0,18}") String> detailMediaIds) {
    public VoucherMediaQuery {
        detailMediaIds = detailMediaIds == null ? List.of() : List.copyOf(detailMediaIds);
    }
}
