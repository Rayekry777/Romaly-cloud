package com.roamly.clients.trade;

import com.roamly.api.trade.VoiceTradeContract.*;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** 只允许受限查询和预览，不持有公开确认端点。 */
@FeignClient(
        name = "roamly-trade",
        contextId = "voiceProposalClient",
        configuration = VoiceProposalConfiguration.class)
public interface VoiceProposalClient {
    @PostMapping("/internal/v1/voice/proposals")
    List<Card> propose(
            @RequestHeader("Authorization") String bearer,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String trace,
            @RequestBody TradeRequest request);
}
