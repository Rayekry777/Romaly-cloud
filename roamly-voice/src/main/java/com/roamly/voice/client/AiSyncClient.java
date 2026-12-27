package com.roamly.voice.client;

import com.roamly.voice.config.AiSyncSigning;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

/** 仅用于配置拉取与回执，无业务用户、授权令牌或管理接口访问能力。 */
@FeignClient(name = "roamly-platform", contextId = "aiSync", configuration = AiSyncSigning.class)
public interface AiSyncClient {
    @PostMapping("/internal/v1/ai/sync")
    Map<String, Object> sync(@RequestBody Map<String, Object> heartbeat);
}
