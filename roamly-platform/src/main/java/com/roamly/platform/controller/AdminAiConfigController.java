package com.roamly.platform.controller;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.result.Result;
import com.roamly.platform.service.AiReleaseService;
import com.roamly.platform.service.AiReleaseService.*;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.platform.security.AdminAuthorityService;
import jakarta.servlet.http.HttpServletRequest;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 平台管理员 AI 控制面，服务端固定当前部署环境。 */
@Slf4j
@RestController
@RequestMapping("/v1/admin/ai")
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "AI 配置中心")
@RequiredArgsConstructor
public class AdminAiConfigController {
    private final AiReleaseService service;
    private final HttpServletRequest request;

    private long require(String permission) {
        var authority = (AdminAuthority) request.getAttribute(AdminAuthorityService.ATTRIBUTE);
        if (authority == null || !"PLATFORM_ADMIN".equals(String.valueOf(authority.role()))
                || !authority.permissions().contains(permission))
            throw BusinessException.forbidden("ADMIN_FORBIDDEN", "仅允许具备对应权限的平台管理员操作");
        log.debug("[AI 配置] 管理入口已授权，权限={}", permission);
        return Long.parseLong(authority.id());
    }

    /** 读取当前配置和草稿。 */
    @GetMapping("/config")
    @Operation(summary = "读取当前配置和草稿", operationId = "getAdminAiConfig")
    public Result<Map<String, Object>> getAdminAiConfig() {
        require("AI_READ");
        return Result.ok(service.current());
    }

    /** 保存不可变草稿。 */
    @PutMapping("/draft")
    @Operation(summary = "保存不可变草稿", operationId = "putAdminAiDraft")
    public Result<Map<String, Object>> putAdminAiDraft(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody Draft body) {
        long actor = require("AI_EDIT");
        return Result.ok(service.draft(actor, key, body, true));
    }

    /** 校验配置和差异。 */
    @PostMapping("/draft/validate")
    @Operation(summary = "校验配置和差异", operationId = "postAdminAiDraftValidate")
    public Result<Map<String, Object>> postAdminAiDraftValidate(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody Draft body) {
        long actor = require("AI_EDIT");
        return Result.ok(service.draft(actor, key, body, false));
    }

    /** 检查实例或明确进行额度内试调。 */
    @PostMapping("/probes")
    @Operation(summary = "检查实例或明确进行额度内试调", operationId = "postAdminAiProbes")
    public Result<Map<String, Object>> postAdminAiProbes(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody Probe body) {
        long actor = require("AI_PUBLISH");
        return Result.ok(service.probe(actor, key, body));
    }

    /** 申请短期发布或回滚确认。 */
    @PostMapping("/confirmations")
    @Operation(summary = "申请短期发布或回滚确认", operationId = "postAdminAiConfirmations")
    public Result<Map<String, Object>> postAdminAiConfirmations(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody Command body) {
        long actor = require("ROLLBACK".equals(body.action()) ? "AI_ROLLBACK" : "AI_PUBLISH");
        return Result.ok(service.confirm(actor, key, body));
    }

    /** 确认发布草稿。 */
    @PostMapping("/releases")
    @Operation(summary = "确认发布草稿", operationId = "postAdminAiReleases")
    public Result<Map<String, Object>> postAdminAiReleases(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody Command body) {
        long actor = require("AI_PUBLISH");
        return Result.ok(service.release(actor, key, body, "PUBLISH"));
    }

    /** 查阅目标清单和加载回执。 */
    @GetMapping("/releases/{id}")
    @Operation(summary = "查阅目标清单和加载回执", operationId = "getAdminAiReleasesId")
    public Result<Map<String, Object>> getAdminAiReleasesId(@PathVariable String id) {
        require("AI_READ");
        return Result.ok(service.status(id));
    }

    /** 按本人幂等键回查发布。 */
    @GetMapping("/releases/by-request/{key}")
    @Operation(summary = "按本人幂等键回查发布", operationId = "getAdminAiReleasesByRequestKey")
    public Result<Map<String, Object>> getAdminAiReleasesByRequestKey(@PathVariable String key) {
        long actor = require("AI_READ");
        return Result.ok(service.byRequest(actor, key));
    }

    /** 确认回滚为更高版本。 */
    @PostMapping("/rollbacks")
    @Operation(summary = "确认回滚为更高版本", operationId = "postAdminAiRollbacks")
    public Result<Map<String, Object>> postAdminAiRollbacks(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody Command body) {
        long actor = require("AI_ROLLBACK");
        return Result.ok(service.release(actor, key, body, "ROLLBACK"));
    }

    /** 分页查看版本与操作者。 */
    @GetMapping("/revisions")
    @Operation(summary = "分页查看版本与操作者", operationId = "getAdminAiRevisions")
    public Result<Map<String, Object>> getAdminAiRevisions(@RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        require("AI_READ");
        return Result.ok(service.history(page, size));
    }

    /** 查看不可变版本。 */
    @GetMapping("/revisions/{id}")
    @Operation(summary = "查看不可变版本", operationId = "getAdminAiRevisionsId")
    public Result<Map<String, Object>> getAdminAiRevisionsId(@PathVariable String id) {
        require("AI_READ");
        return Result.ok(service.revision(id));
    }

    /** 查看服务端能力白名单。 */
    @GetMapping("/capabilities")
    @Operation(summary = "查看服务端能力白名单", operationId = "getAdminAiCapabilities")
    public Result<Map<String, Object>> getAdminAiCapabilities() {
        require("AI_READ");
        return Result.ok(service.capabilities());
    }

    /** 查看实例使用量及配额池状态。 */
    @GetMapping("/usage")
    @Operation(summary = "查看实例使用量及配额池状态", operationId = "getAdminAiUsage")
    public Result<Map<String, Object>> getAdminAiUsage() {
        require("AI_READ");
        return Result.ok(service.usage());
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.roamly.platform.service.AiEvaluationService evaluations;

    /** 真实试调须有发布权限。 */
    @PostMapping("/evaluations/preview")
    @Operation(operationId="previewAiEvaluation",summary="预览评测版本和调用预算")
    public Result<Map<String,Object>> previewAiEvaluation(@Valid @RequestBody com.roamly.platform.service.AiEvaluationService.Input input) {
        return Result.ok(evaluations.preview(require("LIVE".equals(input.mode()) ? "AI_PUBLISH" : "AI_EDIT"), input));
    }

    /** 校验预览摘要，同键重试只读取已受理任务。 */
    @PostMapping("/evaluations")
    @Operation(operationId="startAiEvaluation",summary="确认启动隔离评测")
    public Result<Map<String,Object>> startAiEvaluation(@RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody com.roamly.platform.service.AiEvaluationService.Start input) {
        return Result.ok(evaluations.start(require(input.confirmLive() ? "AI_PUBLISH" : "AI_EDIT"), key, input));
    }

    /** 审计读取当前环境匿名执行记录。 */
    @GetMapping("/diagnostics")
    @Operation(operationId="getAiDiagnostics",summary="审计查看匿名执行轨迹和当前草稿验收")
    public Result<Map<String,Object>> getAiDiagnostics() {
        return Result.ok(evaluations.diagnostics(require("AI_PUBLISH")));
    }

    /** 查询本人历史评测。 */
    @GetMapping("/evaluations")
    @Operation(operationId="listAiEvaluations",summary="查询本人的历史评测报告")
    public Result<java.util.List<Map<String,Object>>> listAiEvaluations() {
        return Result.ok(evaluations.recent(require("AI_READ")));
    }

    /** 仅返回当前操作者的报告。 */
    @GetMapping("/evaluations/{id}")
    @Operation(operationId="getAiEvaluation",summary="读取本环境评测进度和逐项结果")
    public Result<Map<String,Object>> getAiEvaluation(@PathVariable String id) {
        return Result.ok(evaluations.report(require("AI_READ"), id));
    }

    /** 撤销该任务尚未发起的外呼。 */
    @PostMapping("/evaluations/{id}/cancel")
    @Operation(operationId="cancelAiEvaluation",summary="取消未完成的评测")
    public Result<Map<String,Object>> cancelAiEvaluation(@PathVariable String id,
            @org.springframework.web.bind.annotation.RequestParam(required=false) String side) {
        long actor = require("AI_READ");
        return Result.ok(side == null ? evaluations.cancel(actor,id) : evaluations.cancelSide(actor,id,side));
    }
}
