package com.roamly.identity.controller.internal;

import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.repository.AgentRetentionRepository;
import com.roamly.identity.repository.AgentRetentionRepository.Window;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 独立签名授权，只提供影响汇总，不开放清理接口。 */
@Hidden
@RestController
@RequiredArgsConstructor
public class AgentRetentionController {
    private final AgentRetentionRepository repository;

    /** 按身份服务时钟计算新增失效的记忆证据数量。 */
    @GetMapping("/internal/v1/agent-retention/{previous}/{next}")
    public Map<String, Long> preview(@PathVariable int previous, @PathVariable int next) {
        if (previous > 365 || next < 1 || previous <= next)
            throw BusinessException.badRequest("INVALID_RETENTION", "保留期范围无效");
        return repository.preview(new Window(previous, next, System.currentTimeMillis()));
    }
}
