package com.roamly.trade.controller;

import com.roamly.trade.result.Result;
import com.roamly.trade.service.VoiceTradeService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.web.bind.annotation.*;

/** 唯一的消费者卡片提交入口，模型不持有执行工具。 */
@RestController
@Tag(name = "语音助手交易")
@SecurityRequirement(name = "BearerAuth")
@RequestMapping("/v1/voice/actions")
@lombok.RequiredArgsConstructor
@io.swagger.v3.oas.annotations.responses.ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "操作成功",
            useReturnTypeSchema = true),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "400",
            description = "请求不合法"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "401",
            description = "登录已失效"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "404",
            description = "资源不存在"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "409",
            description = "状态或报价已变化"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "503",
            description = "功能关闭或依赖不可用")
})
public class VoiceActionController {
    private final VoiceTradeService trade;

    public record Confirm(@NotBlank @Size(max = 36) String sessionId) {}

    // 在进入写事务前完成内容协商，避免业务已提交才发现客户端不能接收 JSON。
    @PostMapping(value="/{actionId}/confirm", produces="application/json")
    @Operation(operationId = "confirmVoiceAction", summary = "点击确认当前交易卡片")
    public Result<VoiceTradeService.Outcome> confirm(
            @PathVariable String actionId, @Valid @RequestBody Confirm body) {
        return Result.ok(trade.confirm(actionId, body.sessionId()));
    }

    @GetMapping("/{actionId}")
    @Operation(operationId = "getVoiceAction", summary = "核对个人操作结果")
    public Result<VoiceTradeService.Outcome> result(@PathVariable String actionId) {
        return Result.ok(trade.outcome(actionId));
    }
}
