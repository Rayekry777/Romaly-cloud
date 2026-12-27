package com.roamly.voice.client;

import com.roamly.voice.config.MemorySigning;

import lombok.RequiredArgsConstructor;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 异步轮次显式传入已校验的登录头，禁止缓存令牌或在 URL 传播。 */
@Component
@RequiredArgsConstructor
public class AgentMemoryClient {
    private final Endpoint endpoint;

    public record Expression(String eventId, String text, long occurredAtEpochMillis) {}

    @FeignClient(
            name = "roamly-identity",
            contextId = "agentMemory",
            configuration = MemorySigning.class)
    public interface Endpoint {
        @GetMapping("/internal/v1/memory")
        Map<String, String> read(@RequestHeader("Authorization") String bearer,
                @RequestParam("retentionDays") int retentionDays);

        @PostMapping("/internal/v1/memory/expressions")
        void express(@RequestHeader("Authorization") String bearer, @RequestBody Expression body);
    }

    /** 读取当前本人偏好，不接受参数指定其他消费者。 */
    public Map<String, String> read(String bearer, int retentionDays) {
        if (retentionDays < 1 || retentionDays > 365) throw new IllegalArgumentException("invalid retention");
        return endpoint.read(bearer, retentionDays);
    }

    /** 仅提交本人长期表达的候选句，最终由身份服务白名单和版本控制。 */
    public void express(String bearer, String eventId, String text, long occurredAtEpochMillis) {
        if (text == null || text.length() > 40) return;
        endpoint.express(bearer, new Expression(eventId, text, occurredAtEpochMillis));
    }
}
