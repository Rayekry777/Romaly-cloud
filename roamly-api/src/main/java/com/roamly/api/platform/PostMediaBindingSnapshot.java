package com.roamly.api.platform;

import java.util.List;

/** 动态媒体准备、提交与恢复的权威快照。 */
public record PostMediaBindingSnapshot(
        String postId,
        String operationId,
        String state,
        List<PostMediaSummary> media) {
    public PostMediaBindingSnapshot {
        media = media == null ? List.of() : List.copyOf(media);
    }
}
