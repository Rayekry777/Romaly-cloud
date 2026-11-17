package com.roamly.support.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 不可覆盖的客服工单转交记录。 */
@Schema(description = "客服转交记录")
public record CustomerServiceTransferVO(
        @Schema(type = "string") String id,
        @Schema(type = "string") String ticketId,
        @Schema(type = "string") String fromAdminId,
        @Schema(type = "string") String toAdminId,
        @Schema(type = "string") String operatorAdminId,
        String reason,
        LocalDateTime createTime) {
}
