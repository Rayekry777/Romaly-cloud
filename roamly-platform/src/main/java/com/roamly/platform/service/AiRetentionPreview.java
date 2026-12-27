package com.roamly.platform.service;

import com.roamly.platform.config.RetentionSigning;
import lombok.RequiredArgsConstructor;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 平台不读取身份域数据库，仅请求新增失效的证据条数。 */
@Service
@RequiredArgsConstructor
public class AiRetentionPreview {
    private final Endpoint endpoint;

    @FeignClient(name = "roamly-identity", contextId = "retentionPreview", configuration = RetentionSigning.class)
    public interface Endpoint {
        @GetMapping("/internal/v1/agent-retention/{previous}/{next}")
        Map<String, Long> count(@PathVariable("previous") int previous, @PathVariable("next") int next);
    }

    /** 仅在缩短保留期时通过独立签名发起只读检查。 */
    public Map<String, Long> count(int previous, int next) { return endpoint.count(previous, next); }
}
