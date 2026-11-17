package com.roamly.support.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** 客服消息中已绑定附件的安全摘要。 */
@Schema(description = "客服附件")
public record CustomerServiceAttachmentVO(
        @Schema(type = "string", pattern = "^[1-9][0-9]*$") String id,
        @Schema(type = "string", pattern = "^[1-9][0-9]*$") String ticketId,
        @Schema(type = "string", pattern = "^[1-9][0-9]*$") String messageId,
        String status, String originalFilename, String mimeType, long byteSize,
        String contentPath) {}
