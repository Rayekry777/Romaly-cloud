package com.roamly.voice.controller;

import com.roamly.voice.result.Result;
import com.roamly.voice.service.VoiceSessions;
import com.roamly.voice.service.TurnEventStore;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import com.roamly.voice.service.dialogue.Dialogue.Reply;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.*;

/** 消费者助手的会话操作。 */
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

    @GetMapping("/{sessionId}/turns/{turnId}")
    @Operation(operationId = "getVoiceTurn", summary = "只读查询当前轮次进度与答复")
    public Result<Reply> progress(
            @io.swagger.v3.oas.annotations.Parameter(description = "消费者本人的会话编号") @PathVariable
                    String sessionId,
            @io.swagger.v3.oas.annotations.Parameter(description = "原轮次编号") @PathVariable
                    String turnId) {
        return Result.ok(sessions.progress(sessionId, turnId));
    }

    /** 流式响应直接写 UTF-8 NDJSON，无业务响应外壳。 */
    @GetMapping(value="/{sessionId}/turns/{turnId}/events", produces="application/x-ndjson")
    @Operation(operationId="streamVoiceTurn", summary="续读已授权问答的流式片段，每行一个 UTF-8 事件")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="逐行返回事件",
            content=@io.swagger.v3.oas.annotations.media.Content(mediaType="application/x-ndjson",
                    schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=TurnEventStore.Event.class)))
    public ResponseEntity<StreamingResponseBody> events(@PathVariable String sessionId,
            @PathVariable String turnId, @RequestParam(defaultValue="0") long afterSeq,
            jakarta.servlet.http.HttpServletResponse response) {
        // 鉴权、归属与游标检查必须在异步写出之前完成。
        var stream = sessions.stream(sessionId, turnId, afterSeq);
        return ResponseEntity.ok().header("Cache-Control","no-store, no-transform")
                .header("X-Accel-Buffering","no")
                .contentType(org.springframework.http.MediaType.parseMediaType("application/x-ndjson"))
                .body(output -> stream.writeTo(new java.io.FilterOutputStream(output) {
                    @Override public void write(byte[] bytes, int offset, int length) throws java.io.IOException {
                        out.write(bytes, offset, length);
                    }

                    // Spring MVC 7 默认屏蔽 body.flush()，每条 NDJSON 写完要刷新 Servlet 响应。
                    @Override public void flush() throws java.io.IOException {
                        response.flushBuffer();
                    }
                }));
    }

    /** 结束当前生成，保留已显示的选择。 */
    @PostMapping("/{sessionId}/turns/{turnId}/cancel")
    @Operation(operationId="cancelVoiceTurn", summary="按代次停止回答并保留可见选择")
    public Result<Reply> cancel(@PathVariable String sessionId, @PathVariable String turnId,
            @Valid @RequestBody VoiceSessions.Cancel body) {
        return Result.ok(sessions.cancel(sessionId,turnId,body));
    }

    @DeleteMapping("/{sessionId}")
    @Operation(operationId = "closeVoiceSession", summary = "结束助手会话，撤回未提交的卡片")
    public Result<Boolean> close(@PathVariable String sessionId) {
        sessions.close(sessionId);
        return Result.ok(true);
    }

    @PostMapping("/{sessionId}/comparisons/{turnId}")
    @Operation(operationId="startVoiceComparison",summary="创建本人套餐核验任务")
    public Result<java.util.Map<String,Object>> startVoiceComparison(@PathVariable String sessionId,@PathVariable String turnId) {
        return Result.ok(sessions.comparison(sessionId,turnId,"start"));
    }

    @GetMapping("/{sessionId}/comparisons/{turnId}")
    @Operation(operationId="readVoiceComparison",summary="读取本人套餐核验任务")
    public Result<java.util.Map<String,Object>> readVoiceComparison(@PathVariable String sessionId,@PathVariable String turnId) {
        return Result.ok(sessions.comparison(sessionId,turnId,"read"));
    }

    @DeleteMapping("/{sessionId}/comparisons/{turnId}")
    @Operation(operationId="cancelVoiceComparison",summary="取消本人套餐核验任务")
    public Result<java.util.Map<String,Object>> cancelVoiceComparison(@PathVariable String sessionId,@PathVariable String turnId) {
        return Result.ok(sessions.comparison(sessionId,turnId,"cancel"));
    }
}
