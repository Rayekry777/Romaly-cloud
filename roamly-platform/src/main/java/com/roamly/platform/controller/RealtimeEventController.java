package com.roamly.platform.controller;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.realtime.AdminEventTicketService;
import com.roamly.platform.realtime.AdminEventTicketView;
import com.roamly.platform.realtime.AdminSseSessionRegistry;
import com.roamly.platform.result.Result;
import com.roamly.platform.security.AdminAuthorityService;

import com.roamly.api.identity.AdminAuthority;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 签发管理端一次性票据并建立只读SSE刷新连接。 */
@Validated
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "实时事件与固定二维码")
public class RealtimeEventController {
    private final AdminEventTicketService tickets;
    private final AdminAuthorityService authority;
    private final AdminSseSessionRegistry sessions;

    public RealtimeEventController(AdminEventTicketService tickets,
            AdminAuthorityService authority, AdminSseSessionRegistry sessions) {
        this.tickets = tickets;
        this.authority = authority;
        this.sessions = sessions;
    }

    /** 当前管理员使用Bearer换取30秒一次性SSE票据。 */
    @PostMapping("/v1/admin/event-tickets")
    @Operation(summary = "申请管理事件票据", operationId = "RealtimeEventController_ticket")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "票据签发成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "401", description = "登录无效或已过期"),
        @ApiResponse(responseCode = "403", description = "必须先修改密码"),
        @ApiResponse(responseCode = "503", description = "身份或实时连接存储不可用")})
    public Result<AdminEventTicketView> ticket(HttpServletRequest request) {
        return Result.ok(tickets.issue((AdminAuthority) request.getAttribute(AdminAuthorityService.ATTRIBUTE)));
    }

    /** 原子消费票据，重新确认管理员当前状态后建立事件流。 */
    @GetMapping(value = "/v1/admin/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "订阅管理事件", operationId = "RealtimeEventController_events")
    @SecurityRequirements
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "事件流已建立"),
        @ApiResponse(responseCode = "400", description = "票据参数缺失或格式无效"),
        @ApiResponse(responseCode = "401", description = "票据绑定的管理员已停用"),
        @ApiResponse(responseCode = "403", description = "事件票据无效或已过期"),
        @ApiResponse(responseCode = "503", description = "身份或实时连接存储不可用")})
    public SseEmitter events(
            @RequestParam @NotBlank @Pattern(regexp = "[a-f0-9]{32}") String ticket,
            HttpServletRequest request) {
        String adminId = tickets.consume(ticket);
        if (adminId == null) {
            throw BusinessException.forbidden("EVENT_TICKET_INVALID", "事件票据无效或已过期");
        }
        AdminAuthority current = authority.currentById(adminId, request);
        SseEmitter emitter = sessions.register(current.id(), current.permissions());
        try {
            emitter.send(SseEmitter.event().name("connected").data(Map.of("type", "CONNECTED")));
        } catch (IOException | IllegalStateException exception) {
            emitter.completeWithError(exception);
        }
        return emitter;
    }
}
