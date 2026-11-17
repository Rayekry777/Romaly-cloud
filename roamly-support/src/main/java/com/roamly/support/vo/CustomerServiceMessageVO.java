package com.roamly.support.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;
import java.util.List;

/** 消费者可见的客服公开消息。 */
@Schema(description = "客服消息")
public record CustomerServiceMessageVO(
        @Schema(type = "string", pattern = "^[1-9][0-9]*$") String id,
        @Schema(type = "string", pattern = "^[1-9][0-9]*$") String ticketId,
        String senderType,
        @Schema(type = "string", pattern = "^[1-9][0-9]*$", nullable = true) String senderId,
        String visibility, String messageType, String content,
        LocalDateTime createTime, List<CustomerServiceAttachmentVO> attachments) {
    public CustomerServiceMessageVO {
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }
}
