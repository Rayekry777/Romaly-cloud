package com.roamly.identity.controller;

import com.roamly.api.identity.AgentHistory.*;
import com.roamly.identity.result.ErrorResult;
import com.roamly.identity.result.Result;
import com.roamly.identity.security.CurrentUserProvider;
import com.roamly.identity.service.AgentHistoryService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.PositiveOrZero;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.web.bind.annotation.*;

/** 历史记录与跨设备续聊，只允许消费者操作本人数据。 */
@RestController
@RequiredArgsConstructor
@Slf4j
@RequestMapping("/v1/voice/conversations")
@Tag(name = "助手历史对话")
@SecurityRequirement(name = "BearerAuth")
@ApiResponses({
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
public class AgentHistoryController {
    private final AgentHistoryService service;
    private final CurrentUserProvider current;

    @ModelAttribute
    void checkQuery(jakarta.servlet.http.HttpServletRequest request) {
        var allowed = switch (request.getMethod()) {
            case "GET" -> request.getRequestURI().endsWith("/messages")
                    ? java.util.Set.of("before", "limit") : java.util.Set.of("cursor", "limit");
            case "DELETE" -> java.util.Set.of("expectedRevision");
            default -> java.util.Set.<String>of();
        };
        if (request.getParameterMap().entrySet().stream()
                .anyMatch(e -> !allowed.contains(e.getKey()) || e.getValue().length != 1))
            throw com.roamly.identity.exception.BusinessException.badRequest(
                    "UNSUPPORTED_PARAMETER", "对话查询参数不正确");
    }

    @PostMapping
    @ApiResponse(responseCode = "200", description = "操作成功",
            content = @Content(schema = @Schema(implementation = ConversationResult.class)))
    @Operation(operationId = "createAgentConversation", summary = "按本人创建请求编号幂等建立历史会话")
    public Result<Conversation> create(@Valid @RequestBody Create input) {
        log.info("[助手历史] 创建对话");
        return Result.ok(service.create(current.requireUserId(), input));
    }

    @GetMapping
    @ApiResponse(responseCode = "200", description = "操作成功",
            content = @Content(schema = @Schema(implementation = ConversationPageResult.class)))
    @Operation(operationId = "listAgentConversations", summary = "按最近更新时间倒序查看本人有效会话")
    public Result<ConversationPage> list(
            @Parameter(description = "上一页返回的 nextCursor") @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int limit) {
        log.debug("[助手历史] 查看对话列表");
        return Result.ok(service.list(current.requireUserId(), cursor, limit));
    }

    @GetMapping("/{id}/messages")
    @ApiResponse(responseCode = "200", description = "操作成功",
            content = @Content(schema = @Schema(implementation = MessagePageResult.class)))
    @Operation(operationId = "listAgentConversationMessages", summary = "回看本人对话，向前分页")
    public Result<MessagePage> messages(
            @Parameter(description = "历史会话编号") @PathVariable String id,
            @Parameter(description = "不含该位置，使用上一页 nextBefore")
                    @Positive @RequestParam(required = false) Long before,
            @RequestParam(defaultValue = "30") @Min(1) @Max(50) int limit) {
        log.debug("[助手历史] 查看历史消息");
        return Result.ok(service.messages(current.requireUserId(), id, before, limit));
    }

    @PutMapping("/{id}")
    @ApiResponse(responseCode = "200", description = "操作成功",
            content = @Content(schema = @Schema(implementation = ConversationResult.class)))
    @Operation(operationId = "renameAgentConversation", summary = "以读取版本重命名本人对话")
    public Result<Conversation> rename(
            @Parameter(description = "历史会话编号") @PathVariable String id,
            @Valid @RequestBody Rename input) {
        log.info("[助手历史] 修改对话标题");
        return Result.ok(service.rename(current.requireUserId(), id, input));
    }

    @DeleteMapping("/{id}")
    @ApiResponse(responseCode = "200", description = "操作成功",
            content = @Content(schema = @Schema(implementation = DeletionResult.class)))
    @Operation(operationId = "deleteAgentConversation", summary = "删除本人对话及消息，不清除偏好或订单")
    public Result<Boolean> delete(
            @Parameter(description = "历史会话编号") @PathVariable String id,
            @Parameter(description = "当前对话版本") @PositiveOrZero @RequestParam long expectedRevision) {
        log.info("[助手历史] 删除对话");
        service.delete(current.requireUserId(), id, expectedRevision);
        return Result.ok(true);
    }
}
