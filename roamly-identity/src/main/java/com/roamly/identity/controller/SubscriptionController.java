package com.roamly.identity.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.roamly.identity.service.AdminAuthService;
import com.roamly.identity.service.SubscriptionService;
import com.roamly.identity.service.SubscriptionService.*;
import com.roamly.identity.result.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@SecurityRequirement(name="BearerAuth")
public class SubscriptionController {
    private final SubscriptionService service;
    private final AdminAuthService admin;

    @GetMapping("/v1/users/me/subscriptions")
    @Operation(summary="用户微信提醒")
    public Result<List<Option>> options() {
        return Result.ok(service.options(StpUtil.getLoginIdAsLong()));
    }

    @PostMapping("/v1/users/me/subscriptions")
    @Operation(summary="记录微信授权结果或撤销等待")
    public Result<List<Option>> record(@RequestBody Choice choice) {
        return Result.ok(service.record(StpUtil.getLoginIdAsLong(),choice));
    }

    @PostMapping("/v1/users/me/subscriptions/open")
    @Operation(summary="解析本人微信通知落地页")
    public Result<String> open(@RequestBody Map<String,String> request) {
        return Result.ok(service.landing(StpUtil.getLoginIdAsLong(),request.get("notice")));
    }

    @GetMapping("/v1/admin/subscriptions")
    @Operation(summary="微信订阅看板")
    public Result<Board> board() {
        admin.requirePermission("SUBSCRIPTION_MANAGE");
        return Result.ok(service.board());
    }

    @PostMapping("/v1/admin/subscriptions/sync")
    @Operation(summary="从微信同步一次性模板")
    public Result<Board> sync() {
        admin.requirePermission("SUBSCRIPTION_MANAGE");
        return Result.ok(service.sync(admin.currentAdminId()));
    }

    @PostMapping("/v1/admin/subscriptions/check")
    @Operation(summary="只读验证五类订阅链路")
    public Result<Map<String,Boolean>> check() {
        admin.requirePermission("SUBSCRIPTION_MANAGE");
        return Result.ok(service.check(admin.currentAdminId()));
    }

    @PutMapping("/v1/admin/subscriptions")
    @Operation(summary="启停订阅主题")
    public Result<Board> change(@RequestBody Change change) {
        admin.requirePermission("SUBSCRIPTION_MANAGE");
        return Result.ok(service.change(admin.currentAdminId(),change));
    }
}
