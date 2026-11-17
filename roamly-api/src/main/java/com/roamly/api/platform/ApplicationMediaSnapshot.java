package com.roamly.api.platform;

import java.util.List;

/** 按营业执照、经营图顺序返回的申请媒体权威快照。 */
public record ApplicationMediaSnapshot(List<BusinessMediaSummary> media) {
    public ApplicationMediaSnapshot {
        media = media == null ? List.of() : List.copyOf(media);
    }
}
