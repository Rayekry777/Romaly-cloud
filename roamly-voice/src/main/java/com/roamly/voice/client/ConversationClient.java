package com.roamly.voice.client;

import com.roamly.api.identity.AgentHistory.*;
import com.roamly.voice.config.ConversationSigning;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

/** 仅用于已登录的本人历史，不允许通过 URL 传递私有对话。 */
@FeignClient(name = "roamly-identity", contextId = "agentHistory", configuration = ConversationSigning.class)
public interface ConversationClient {
    @PostMapping("/internal/v1/agent-history/lookup")
    Snapshot lookup(@RequestHeader("Authorization") String bearer, @RequestBody Lookup body);

    @PostMapping("/internal/v1/agent-history/begin")
    Accepted begin(@RequestHeader("Authorization") String bearer, @RequestBody Start body);

    @PostMapping("/internal/v1/agent-history/save")
    boolean save(@RequestHeader("Authorization") String bearer, @RequestBody Progress body);
}
