package com.roamly.api.platform;

import java.util.List;

/** 团购商品媒体准备、提交与恢复的权威快照。 */
public record VoucherMediaBindingSnapshot(
        String productId,
        String operationId,
        String state,
        BusinessMediaSummary cover,
        List<BusinessMediaSummary> details) {
    public VoucherMediaBindingSnapshot {
        details = details == null ? List.of() : List.copyOf(details);
    }
}
