package com.roamly.platform.controller;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.result.Result;
import com.roamly.platform.service.StorageInspector;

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
@RequestMapping("/v1/admin/storage")
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "存储管理")
@RequiredArgsConstructor
public class AdminStorageController {
    private final StorageInspector service;
    private final HttpServletRequest request;

    private long require(String permission) {
        var authority = (AdminAuthority) request.getAttribute(AdminAuthorityService.ATTRIBUTE);
        if (authority == null || !"PLATFORM_ADMIN".equals(String.valueOf(authority.role()))
                || !authority.permissions().contains(permission))
            throw BusinessException.forbidden("ADMIN_FORBIDDEN", "仅允许具备对应权限的平台管理员操作");
        log.debug("[存储管理] 管理入口已授权，权限={}", permission);
        return Long.parseLong(authority.id());
    }

    @GetMapping("/summary")
    @Operation(summary="存储台账概览",operationId="storageSummary")
    public Result<Map<String,Object>> summary() {
        require("STORAGE_READ");
        return Result.ok(service.summary());
    }

    @GetMapping("/files")
    @Operation(summary="受管文件",operationId="storageFiles")
    public Result<java.util.List<Map<String,Object>>> files(@RequestParam(defaultValue="") String cursor) {
        require("STORAGE_READ");
        return Result.ok(service.files(cursor,false));
    }

    @GetMapping("/findings")
    @Operation(summary="待核对文件",operationId="storageFindings")
    public Result<java.util.List<Map<String,Object>>> findings(@RequestParam(defaultValue="") String cursor) {
        require("STORAGE_READ");
        return Result.ok(service.files(cursor,true));
    }

    @GetMapping("/inventory")
    @Operation(summary="只读清点受管存储对象",operationId="storageInventory")
    public Result<Map<String,Object>> inventory() {
        require("STORAGE_MANAGE");
        return Result.ok(service.inventory());
    }

    @GetMapping("/jobs")
    @Operation(summary="文件复查历史",operationId="storageJobs")
    public Result<java.util.List<Map<String,Object>>> jobs() {
        require("STORAGE_READ");
        return Result.ok(service.jobs());
    }

    @PostMapping("/scans")
    @Operation(summary="核验最久未检查的一批文件",operationId="storageScans")
    public Result<Integer> scan() {
        require("STORAGE_MANAGE");
        return Result.ok(service.scan());
    }

    @PostMapping("/actions/preview")
    @Operation(summary="生成文件复查凭证",operationId="storageActionsPreview")
    public Result<String> preview(@RequestBody Map<String,String> body) {
        return Result.ok(service.preview(require("STORAGE_MANAGE"),body.get("ref"),body.get("reason")));
    }

    @PostMapping("/actions/confirm")
    @Operation(summary="确认复查并记录核验结果",operationId="storageActionsConfirm")
    public Result<String> confirm(@RequestBody Map<String,String> body) {
        return Result.ok(service.confirm(require("STORAGE_MANAGE"),body.get("id")));
    }
}
