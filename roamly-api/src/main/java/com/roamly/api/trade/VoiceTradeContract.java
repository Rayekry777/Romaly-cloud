package com.roamly.api.trade;

/** 仅提供展示所需数据，不传递券码或交易凭证。 */
public final class VoiceTradeContract {
    private VoiceTradeContract() {}

    public record Card(
            String kind,
            String id,
            String shopId,
            String title,
            String detail,
            Long payAmount,
            String actionId,
            String expiresAt) {}

    public record TradeRequest(
            String sessionId,
            String turnId,
            long version,
            String op,
            String shopId,
            String targetId,
            int quantity,
            String filter) {}
}
