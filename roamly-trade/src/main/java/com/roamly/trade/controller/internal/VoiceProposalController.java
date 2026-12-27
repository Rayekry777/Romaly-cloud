package com.roamly.trade.controller.internal;

import com.roamly.api.trade.VoiceTradeContract.*;
import com.roamly.trade.service.VoiceTradeService;

import org.springframework.web.bind.annotation.*;

import java.util.List;

/** 签名服务身份与消费者身份双重校验，只有查询和提议权限。 */
@RestController
@lombok.RequiredArgsConstructor
public class VoiceProposalController {
    private final VoiceTradeService trade;

    @PostMapping("/internal/v1/voice/proposals")
    public List<Card> propose(@RequestBody TradeRequest request) {
        return trade.handle(request);
    }
}
