package com.roamly.identity.controller.internal;

import com.roamly.api.identity.AgentHistory.*;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.security.CurrentUserProvider;
import com.roamly.identity.service.AgentHistoryService;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

/** 只解码已验签的请求体。数据归属始终取自登录态，禁止服务代填用户编号。 */
@Hidden
@RestController
@RequestMapping("/internal/v1/agent-history")
@RequiredArgsConstructor
public class AgentHistoryInternalController {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final CurrentUserProvider current;
    private final AgentHistoryService history;

    @PostMapping("/lookup")
    public Snapshot lookup(@RequestAttribute("roamly.history.body") byte[] body) {
        return history.lookup(current.requireUserId(), parse(body, Lookup.class));
    }

    @PostMapping("/begin")
    public Accepted begin(@RequestAttribute("roamly.history.body") byte[] body) {
        return history.begin(current.requireUserId(), parse(body, Start.class));
    }

    @PostMapping("/save")
    public boolean save(@RequestAttribute("roamly.history.body") byte[] body) {
        return history.save(current.requireUserId(), parse(body, Progress.class));
    }

    private static <T> T parse(byte[] raw, Class<T> type) {
        try {
            return java.util.Objects.requireNonNull(JSON.readValue(raw, type));
        } catch (RuntimeException invalid) {
            throw BusinessException.badRequest("INVALID_CONVERSATION", "历史请求格式无效");
        }
    }
}
