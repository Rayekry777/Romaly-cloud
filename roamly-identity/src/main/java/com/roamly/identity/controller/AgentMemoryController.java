package com.roamly.identity.controller;

import com.roamly.identity.dto.AgentMemory.*;
import com.roamly.identity.result.ErrorResult;
import com.roamly.identity.result.Result;
import com.roamly.identity.security.CurrentUserProvider;
import com.roamly.identity.service.AgentMemoryService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.web.bind.annotation.*;

/** 私有记忆与收藏，只允许消费者操作本人数据。 */
@RestController
@RequiredArgsConstructor
@Slf4j
@RequestMapping("/v1/voice")
@Tag(name = "助手记忆与收藏")
@SecurityRequirement(name = "BearerAuth")
@ApiResponses({
    @ApiResponse(responseCode = "200", description = "操作成功", useReturnTypeSchema = true),
    @ApiResponse(
            responseCode = "400",
            description = "参数无效",
            content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(
            responseCode = "401",
            description = "请先登录",
            content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(
            responseCode = "403",
            description = "无权限",
            content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(
            responseCode = "404",
            description = "目标不可见或已删除",
            content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(
            responseCode = "409",
            description = "版本冲突，请刷新",
            content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(
            responseCode = "500",
            description = "服务异常",
            content = @Content(schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(
            responseCode = "503",
            description = "依赖暂不可用",
            content = @Content(schema = @Schema(implementation = ErrorResult.class)))
})
public class AgentMemoryController {
    private final AgentMemoryService service;
    private final CurrentUserProvider current;

    @ModelAttribute
    void rejectUserOverride(jakarta.servlet.http.HttpServletRequest request) {
        if (request.getParameterMap().keySet().stream().anyMatch(key -> !key.equals("version")))
            throw com.roamly.identity.exception.BusinessException.badRequest(
                    "UNSUPPORTED_PARAMETER", "仅允许传入记忆版本");
    }

    @GetMapping("/memories")
    @Operation(operationId = "listAgentMemories", summary = "查询我的记忆及学习设置")
    public Result<View> memories() {
        log.debug("[助手记忆] 查询我的记忆");
        return Result.ok(service.view(current.requireUserId()));
    }

    @PutMapping("/memories/{id}")
    @Operation(operationId = "updateAgentMemory", summary = "编辑一条记忆")
    public Result<View> update(
            @Parameter(description = "偏好键") @PathVariable String id,
            @Valid @RequestBody Edit input) {
        log.info("[助手记忆] 编辑记忆");
        return Result.ok(
                service.change(current.requireUserId(), id, input.value(), input.version()));
    }

    @DeleteMapping("/memories/{id}")
    @Operation(operationId = "deleteAgentMemory", summary = "删除一条记忆")
    public Result<View> delete(
            @Parameter(description = "偏好键") @PathVariable String id,
            @Parameter(description = "当前记忆版本") @RequestParam @PositiveOrZero long version) {
        log.info("[助手记忆] 删除单条记忆");
        return Result.ok(service.change(current.requireUserId(), id, null, version));
    }

    @DeleteMapping("/memories")
    @Operation(operationId = "clearAgentMemories", summary = "清空本人记忆，保留收藏")
    public Result<View> clear(
            @Parameter(description = "当前记忆版本") @RequestParam @PositiveOrZero long version) {
        log.info("[助手记忆] 清空记忆");
        return Result.ok(service.configure(current.requireUserId(), null, version));
    }

    @PutMapping("/memory-settings")
    @Operation(operationId = "updateMemorySettings", summary = "暂停或恢复学习")
    public Result<View> configure(@Valid @RequestBody Settings input) {
        log.info("[助手记忆] 设置学习开关");
        return Result.ok(
                service.configure(
                        current.requireUserId(), input.learningEnabled(), input.version()));
    }

    @GetMapping("/favorites")
    @Operation(operationId = "listAgentFavorites", summary = "查询我的门店收藏")
    public Result<Favorites> favorites() {
        log.debug("[助手收藏] 查询收藏");
        return Result.ok(service.favorites(current.requireUserId()));
    }

    @PutMapping("/favorites/{shopId}")
    @Operation(operationId = "addAgentFavorite", summary = "收藏可见门店")
    public Result<Favorites> add(
            @Parameter(description = "门店 ID") @PathVariable @Positive long shopId) {
        log.debug("[助手收藏] 收藏门店");
        return Result.ok(service.favorite(current.requireUserId(), shopId, true));
    }

    @DeleteMapping("/favorites/{shopId}")
    @Operation(operationId = "removeAgentFavorite", summary = "取消收藏")
    public Result<Favorites> remove(
            @Parameter(description = "门店 ID") @PathVariable @Positive long shopId) {
        log.debug("[助手收藏] 取消收藏");
        return Result.ok(service.favorite(current.requireUserId(), shopId, false));
    }

    @PostMapping("/signals")
    @Operation(operationId = "recordAgentSignal", summary = "记录主动浏览的门店或商品")
    public Result<Receipt> signal(@Valid @RequestBody Signal input) {
        log.debug("[助手学习] 接收浏览事件");
        return Result.ok(service.browse(current.requireUserId(), input));
    }
}
