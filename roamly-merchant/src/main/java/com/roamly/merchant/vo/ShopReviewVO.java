package com.roamly.merchant.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;
import java.util.List;

/** 商户点评公开展示模型。 */
@Schema(name = "ShopReviewVO", description = "商户点评")
public record ShopReviewVO(
        @Schema(type = "string") String id,
        @Schema(type = "string") String shopId,
        UserVO author,
        @Schema(minimum = "1", maximum = "5") int score,
        String content,
        List<ReviewMediaVO> media,
        boolean verifiedConsumption,
        boolean editable,
        @Schema(allowableValues = {"NORMAL", "HIDDEN", "DELETED"}) String status,
        @Schema(format = "date-time") LocalDateTime createdTime,
        @Schema(format = "date-time") LocalDateTime updatedTime) {
    public ShopReviewVO { media = media == null ? List.of() : List.copyOf(media); }
}
