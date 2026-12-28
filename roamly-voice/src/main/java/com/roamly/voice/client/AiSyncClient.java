package com.roamly.voice.client;

import com.roamly.voice.config.AiSyncSigning;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

/** 配置同步和隔离评测使用独立的签名路径，均不传递消费者或管理员凭据。 */
@FeignClient(name = "roamly-platform", contextId = "aiSync", configuration = AiSyncSigning.class)
public interface AiSyncClient {
    @PostMapping("/internal/v1/ai/evaluation")
    Map<String, Object> exchange(@RequestBody Map<String, Object> command);

    @PostMapping("/internal/v1/ai/sync")
    Map<String, Object> sync(@RequestBody Map<String, Object> heartbeat);
}
