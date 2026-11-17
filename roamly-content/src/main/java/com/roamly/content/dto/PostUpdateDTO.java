package com.roamly.content.dto;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 完整替换动态可编辑内容的请求。 */
@Schema(name = "PostUpdateDTO", description = "完整替换动态的可编辑内容")
public record PostUpdateDTO(
        @Size(max = 120)
        @Schema(description = "可选标题，空白值按未填写处理", maxLength = 120, example = "周末探店")
        String title,
        @NotBlank @Size(min = 1, max = 5000)
        @Schema(description = "动态正文", minLength = 1, maxLength = 5000,
                requiredMode = Schema.RequiredMode.REQUIRED)
        String content,
        @Size(max = 9)
        @ArraySchema(maxItems = 9, uniqueItems = true,
                arraySchema = @Schema(description = "完整媒体 ID 列表，按展示顺序排列"),
                schema = @Schema(type = "string", pattern = "^[1-9]\\d*$"))
        List<@NotBlank @Pattern(regexp = "^[1-9]\\d*$") String> mediaIds,
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Boolean shopVisit,
        @Pattern(regexp = "^[1-9]\\d*$") @Schema(type = "string") String sectionId,
        @Pattern(regexp = "^[1-9]\\d*$") @Schema(type = "string") String shopId,
        @DecimalMin("-180.0") @DecimalMax("180.0") Double longitude,
        @DecimalMin("-90.0") @DecimalMax("90.0") Double latitude,
        @Size(max = 128) String locationLabel) {
    public PostUpdateDTO {
        mediaIds = mediaIds == null ? List.of() : List.copyOf(mediaIds);
    }
}
