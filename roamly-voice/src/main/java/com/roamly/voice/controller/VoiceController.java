package com.roamly.voice.controller;

import com.roamly.voice.result.Result;
import com.roamly.voice.service.VoiceSessions;
import com.roamly.voice.service.dialogue.Dialogue.Reply;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.*;

/** 消费者助手的三个会话操作。 */
@RestController
@RequestMapping("/v1/voice/sessions")
@Tag(name = "消费者语音助手")
@SecurityRequirement(name = "BearerAuth")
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
public class VoiceController {
    private final VoiceSessions sessions;

    @PostMapping
    @Operation(operationId = "openVoiceSession", summary = "创建会话或换取一次性音频票据")
    public Result<VoiceSessions.Opened> open(@Valid @RequestBody VoiceSessions.Open body) {
        return Result.ok(sessions.open(body));
    }

    @PostMapping("/{sessionId}/turns")
    @Operation(operationId = "sendVoiceTurn", summary = "提交整轮转写或文字，生成业务卡片")
    public Result<Reply> send(
            @PathVariable String sessionId, @Valid @RequestBody VoiceSessions.Input body) {
        return Result.ok(sessions.turn(sessionId, body));
    }

    @DeleteMapping("/{sessionId}")
    @Operation(operationId = "closeVoiceSession", summary = "结束助手会话，撤回未提交的卡片")
    public Result<Boolean> close(@PathVariable String sessionId) {
        sessions.close(sessionId);
        return Result.ok(true);
    }
}
