package com.roamly.clients.trade;

import com.roamly.infrastructure.security.ServiceRequestProof;

import feign.*;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

import java.time.Clock;

/** 单独授权的交易提议签名，不在日志中记录请求体。 */
public class VoiceProposalConfiguration {
    @Bean
    public Retryer voiceRetryer() {
        return Retryer.NEVER_RETRY;
    }

    @Bean
    public Logger.Level voiceLogLevel() {
        return Logger.Level.NONE;
    }

    @Bean
    public RequestInterceptor voiceSigner(
            @Value("${ray.internal.trade.key-id}") String key,
            @Value("${ray.internal.trade.private-key}") String secret) {
        return t -> {
            if (!"POST".equals(t.method())
                    || !"/internal/v1/voice/proposals".equals(t.url())
                    || t.body() == null
                    || t.body().length > 8192)
                throw new IllegalArgumentException("Invalid voice path");
            var r =
                    new ServiceRequestProof.Request(
                            "roamly-trade",
                            "roamly-voice",
                            "POST",
                            t.url(),
                            null,
                            one(t, ServiceRequestProof.REQUEST_ID),
                            one(t, "traceparent"),
                            one(t, "Authorization"),
                            null,
                            null,
                            t.body());
            t.header(ServiceRequestProof.CALLER, "roamly-voice");
            t.header(
                    ServiceRequestProof.TOKEN,
                    ServiceRequestProof.sign(secret, key, r, Clock.systemUTC()));
        };
    }

    private String one(RequestTemplate t, String key) {
        var h = t.headers().get(key);
        if (h == null || h.size() != 1)
            throw new IllegalArgumentException("Invalid request context");
        return h.iterator().next();
    }
}
