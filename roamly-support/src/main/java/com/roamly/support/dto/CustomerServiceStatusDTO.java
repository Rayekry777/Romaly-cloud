package com.roamly.support.dto;

import com.roamly.support.enums.CustomerServiceTicketStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/** 管理端客服工单状态变更请求。 */
@Schema(description = "客服工单状态变更")
public record CustomerServiceStatusDTO(
        @NotNull CustomerServiceTicketStatus status) {
}
