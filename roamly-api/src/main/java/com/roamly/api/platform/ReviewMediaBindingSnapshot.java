package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 点评媒体操作的权威状态和目标媒体快照。 */
@Schema(description = "点评媒体绑定状态")
public record ReviewMediaBindingSnapshot(
        String reviewId,
        String operationId,
        @Schema(allowableValues = {"PREPARED", "COMMITTED", "ROLLED_BACK"}) String state,
        List<ReviewMediaSummary> media) {
    public ReviewMediaBindingSnapshot {
        media = media == null ? List.of() : List.copyOf(media);
    }
}
