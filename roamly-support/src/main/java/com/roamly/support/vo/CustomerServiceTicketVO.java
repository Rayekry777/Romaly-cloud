package com.roamly.support.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;
import java.util.List;

/** 与单体保持字段一致的客服工单视图。 */
@Schema(description = "客服工单")
public record CustomerServiceTicketVO(
        @Schema(type = "string", pattern = "^[1-9][0-9]*$") String id,
        String ticketNo, String type, String status, String priority,
        String applicantType,
        @Schema(type = "string", pattern = "^[1-9][0-9]*$") String applicantId,
        String relatedUserId, String relatedShopId, String orderId,
        String voucherId, String refundId, String redemptionId,
        String subject, String description, String assigneeAdminId,
        LocalDateTime firstResponseTime, LocalDateTime lastResponseTime,
        LocalDateTime waitingCustomerSince, LocalDateTime waitingMerchantSince,
        LocalDateTime resolvedTime, LocalDateTime closedTime,
        LocalDateTime slaDeadline, boolean slaBreached,
        boolean hasInternalNote, int unreadCount,
        LocalDateTime lastMessageTime, LocalDateTime createTime,
        LocalDateTime updateTime, List<CustomerServiceTagVO> tags,
        List<CustomerServiceMessageVO> messages) {
    public CustomerServiceTicketVO {
        tags = tags == null ? List.of() : List.copyOf(tags);
        messages = messages == null ? List.of() : List.copyOf(messages);
    }
}
