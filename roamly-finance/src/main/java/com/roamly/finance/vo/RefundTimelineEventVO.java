package com.roamly.finance.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 从退款事实和渠道尝试投影出的只读时间线事件。 */
@Schema(name = "RefundTimelineEventVO", description = "退款时间线事件")
public record RefundTimelineEventVO(
        @Schema(description = "事件类型", example = "APPLICATION_CREATED") String type,
        @Schema(description = "展示标题", example = "已提交退款申请") String title,
        @Schema(description = "事件状态", example = "AUTO_APPROVED") String status,
        @Schema(description = "补充说明", nullable = true) String description,
        @Schema(description = "发生时间") LocalDateTime occurredAt) {
}
