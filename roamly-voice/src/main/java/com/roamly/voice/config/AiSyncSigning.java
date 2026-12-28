package com.roamly.voice.config;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** 独立 Feign 上下文，严格限定签名路径、请求体和等待时间。 */
public class AiSyncSigning {
    @Bean
    public Retryer retryer() { return Retryer.NEVER_RETRY; }

    @Bean
    public Logger.Level loggerLevel() { return Logger.Level.NONE; }

    @Bean
    public Request.Options options() {
        return new Request.Options(1, TimeUnit.SECONDS, 2, TimeUnit.SECONDS, false);
    }

    @Bean
    public RequestInterceptor signer(@Value("${RAY_INTERNAL_AI_KEY_ID:}") String keyId,
                                     @Value("${RAY_INTERNAL_AI_PRIVATE_KEY:}") String key) {
        return request -> {
            if (!"POST".equals(request.method()) || !java.util.Set.of("/internal/v1/ai/sync", "/internal/v1/ai/evaluation").contains(request.url())
                    || request.body() == null || request.headers().containsKey("Authorization"))
                throw new IllegalArgumentException("Invalid AI sync");
            String id = UUID.randomUUID().toString();
            String trace = "00-" + id.replace("-", "") + "-1234567890123456-01";
            var signed = new ServiceRequestProof.Request("roamly-platform", "roamly-voice", "POST",
                    request.url(), null, id, trace, null, null, null, request.body());
            request.header(ServiceRequestProof.CALLER, "roamly-voice");
            request.header(ServiceRequestProof.REQUEST_ID, id);
            request.header("traceparent", trace);
            request.header(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(key, keyId, signed, Clock.systemUTC()));
        };
    }
}
