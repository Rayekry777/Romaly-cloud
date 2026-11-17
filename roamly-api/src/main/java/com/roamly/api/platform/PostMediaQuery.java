package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** content查询动态所引用媒体的最小请求。 */
@Schema(description = "动态媒体摘要批量查询")
public record PostMediaQuery(
        @NotNull @Size(max = 9)
        @ArraySchema(maxItems = 9, schema = @Schema(type = "string", pattern = "[1-9][0-9]*"))
        List<@Pattern(regexp = "[1-9][0-9]*", message = "mediaIds必须是正整数字符串") String> mediaIds) {
    public PostMediaQuery {
        mediaIds = mediaIds == null ? null : List.copyOf(mediaIds);
    }
}
