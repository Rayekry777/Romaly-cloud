package com.roamly.platform.realtime;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 管理端SSE一次性连接票据。 */
@Schema(name = "AdminEventTicketVO", description = "管理端SSE一次性连接票据")
public record AdminEventTicketView(
        @Schema(description = "仅可消费一次的32位票据", example = "0123456789abcdef0123456789abcdef") String ticket,
        @Schema(description = "票据失效时间") LocalDateTime expiresAt) {}
