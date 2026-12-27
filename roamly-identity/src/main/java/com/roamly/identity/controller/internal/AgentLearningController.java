package com.roamly.identity.controller.internal;

import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.security.CurrentUserProvider;
import com.roamly.identity.service.AgentMemoryService;

import io.swagger.v3.oas.annotations.Hidden;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

/** 使用独立服务权限和真实消费者会话，表达只解码已验签的有界原始请求体。 */
@RestController
@Hidden
@RequiredArgsConstructor
public class AgentLearningController {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final CurrentUserProvider current;
    private final AgentMemoryService memory;

    record Expression(String eventId, String text, long occurredAtEpochMillis) {}

    @GetMapping("/internal/v1/memory")
    public Map<String, String> read(@RequestParam(defaultValue = "365") int retentionDays) {
        return memory.read(current.requireUserId(), retentionDays);
    }

    @PostMapping("/internal/v1/memory/expressions")
    public void express(@RequestAttribute("roamly.memory.body") byte[] verified) {
        long uid = current.requireUserId();
        Expression command;
        try {
            command = JSON.readValue(verified, Expression.class);
        } catch (RuntimeException invalid) {
            throw BusinessException.badRequest("INVALID_EXPRESSION", "表达格式错误");
        }
        if (command == null) throw BusinessException.badRequest("INVALID_EXPRESSION", "表达格式错误");
        memory.express(uid, command.eventId(), command.text(), command.occurredAtEpochMillis());
    }
}
