package com.roamly.platform.controller;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.result.Result;
import com.roamly.platform.service.OpsAlerts;

import com.roamly.api.identity.AdminAuthority;
import com.roamly.platform.security.AdminAuthorityService;
import jakarta.servlet.http.HttpServletRequest;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/v1/admin/ai/ops")
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "环境告警")
@RequiredArgsConstructor
public class AdminOpsController {
    private final OpsAlerts service;
    private final HttpServletRequest request;

    private long require(String permission) {
        var authority = (AdminAuthority) request.getAttribute(AdminAuthorityService.ATTRIBUTE);
        if (authority == null || !"PLATFORM_ADMIN".equals(String.valueOf(authority.role()))
                || !authority.permissions().contains(permission))
            throw BusinessException.forbidden("ADMIN_FORBIDDEN", "仅允许具备对应权限的平台管理员操作");
        log.debug("[环境告警] 管理入口已授权，权限={}", permission);
        return Long.parseLong(authority.id());
    }

    @GetMapping("/alerts")
    @Operation(summary="当前环境告警及恢复记录",operationId="getOpsAlerts")
    public Result<java.util.List<Map<String,Object>>> alerts() {
        return Result.ok(service.list(require("MONITOR_READ")));
    }

    @PostMapping("/alerts/{id}/read")
    @Operation(summary="标记本人已读",operationId="readOpsAlert")
    public Result<Boolean> read(@PathVariable long id) {
        return Result.ok(service.read(id,require("MONITOR_READ")));
    }

    @PostMapping("/alerts/{id}/ack")
    @Operation(summary="确认当前告警",operationId="ackOpsAlert")
    public Result<Boolean> ack(@PathVariable long id,@RequestBody Map<String,String> body) {
        return Result.ok(service.ack(id,require("ALERT_ACK"),body.get("reason")));
    }
}
