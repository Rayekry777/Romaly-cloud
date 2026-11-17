package com.roamly.merchant.dto;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 创建消费认证点评的请求。 */
@Schema(name = "ShopReviewCreateDTO", description = "创建商户点评")
public record ShopReviewCreateDTO(
        @NotNull @Min(1) @Max(5)
        @Schema(description = "评分，1到5分", minimum = "1", maximum = "5", example = "5",
                requiredMode = Schema.RequiredMode.REQUIRED)
        Integer score,
        @NotBlank @Size(max = 2000)
        @Schema(description = "点评正文，去除首尾空白后1到2000字", minLength = 1, maxLength = 2000,
                requiredMode = Schema.RequiredMode.REQUIRED)
        String content,
        @Size(max = 9)
        @ArraySchema(maxItems = 9, uniqueItems = true,
                arraySchema = @Schema(description = "临时点评媒体ID"),
                schema = @Schema(type = "string", pattern = "^[1-9]\\d*$"))
        List<@NotBlank @Pattern(regexp = "^[1-9]\\d*$") String> mediaIds) {
    public ShopReviewCreateDTO {
        content = content == null ? null : content.trim();
        mediaIds = mediaIds == null ? List.of() : List.copyOf(mediaIds);
    }
}
