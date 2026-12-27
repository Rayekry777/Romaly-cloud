package com.roamly.platform.config;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** 只对影响预览接口签名，不复用管理员会话或用户身份。 */
public class RetentionSigning {
    @Bean
    public Retryer retryer() { return Retryer.NEVER_RETRY; }

    @Bean
    public Logger.Level loggerLevel() { return Logger.Level.NONE; }

    @Bean
    public Request.Options options() {
        return new Request.Options(1, TimeUnit.SECONDS, 3, TimeUnit.SECONDS, false);
    }

    @Bean
    public RequestInterceptor signer(@Value("${RAY_INTERNAL_RETENTION_KEY_ID:}") String keyId,
                                     @Value("${RAY_INTERNAL_RETENTION_PRIVATE_KEY:}") String key) {
        return request -> {
            if (!"GET".equals(request.method()) || !request.url().matches("/internal/v1/agent-retention/[1-9][0-9]{0,2}/[1-9][0-9]{0,2}")
                    || request.body() != null || request.headers().containsKey("Authorization"))
                throw new IllegalArgumentException("Invalid retention preview");
            String id = UUID.randomUUID().toString();
            String trace = "00-" + id.replace("-", "") + "-1234567890123456-01";
            var signed = new ServiceRequestProof.Request("roamly-identity", "roamly-platform", "GET",
                    request.url(), null, id, trace, null, null, null, null);
            request.header(ServiceRequestProof.CALLER, "roamly-platform");
            request.header(ServiceRequestProof.REQUEST_ID, id);
            request.header("traceparent", trace);
            request.header(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(key, keyId, signed, Clock.systemUTC()));
        };
    }
}
