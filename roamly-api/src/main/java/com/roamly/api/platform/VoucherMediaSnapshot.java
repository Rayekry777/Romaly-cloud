package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** platform确认所有权、用途和顺序后的券媒体摘要。 */
@Schema(description = "团购商品媒体摘要快照")
public record VoucherMediaSnapshot(
        BusinessMediaSummary cover,
        List<BusinessMediaSummary> details) {
    public VoucherMediaSnapshot {
        details = List.copyOf(details);
    }
}
