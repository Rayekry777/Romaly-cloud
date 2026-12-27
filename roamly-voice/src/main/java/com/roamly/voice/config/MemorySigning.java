package com.roamly.voice.config;

import com.roamly.infrastructure.security.ServiceRequestProof;

import feign.Logger;
import feign.RequestInterceptor;
import feign.Retryer;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

import java.time.Clock;
import java.util.UUID;

/** 仅装载到私有 Feign 客户端。禁止重试、请求日志与通用路径签名。 */
public class MemorySigning {
    @Bean
    public Retryer retryer() {
        return Retryer.NEVER_RETRY;
    }

    @Bean
    public Logger.Level loggerLevel() {
        return Logger.Level.NONE;
    }

    /** 方法、路径、调用者、追踪与载荷全部纳入防重放签名。 */
    @Bean
    public RequestInterceptor signer(
            @Value("${ray.internal.key-id}") String keyId,
            @Value("${ray.internal.private-key}") String privateKey) {
        return request -> {
            String[] target = request.url().split("[?]", 2);
            String path = target[0];
            String query = target.length == 2 ? target[1] : null;
            var credentials = request.headers().get("Authorization");
            boolean read =
                    "/internal/v1/memory".equals(path)
                            && (query == null || query.matches("retentionDays=([1-9]|[1-9][0-9]|[12][0-9]{2}|3[0-5][0-9]|36[0-5])"))
                            && "GET".equals(request.method())
                            && request.body() == null;
            boolean write =
                    "/internal/v1/memory/expressions".equals(path)
                            && query == null
                            && "POST".equals(request.method())
                            && request.body() != null;
            if (!(read || write) || credentials == null || credentials.size() != 1)
                throw new IllegalArgumentException("Invalid memory command");
            String bearer = credentials.iterator().next();
            if (!bearer.startsWith("Bearer "))
                throw new IllegalArgumentException("Bearer required");
            String id = UUID.randomUUID().toString();
            String trace =
                    "00-"
                            + id.replace("-", "")
                            + "-"
                            + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
                            + "-01";
            var signed =
                    new ServiceRequestProof.Request(
                            "roamly-identity",
                            "roamly-voice",
                            request.method(),
                            path,
                            query,
                            id,
                            trace,
                            bearer,
                            null,
                            null,
                            request.body());
            request.header(ServiceRequestProof.CALLER, "roamly-voice");
            request.header(ServiceRequestProof.REQUEST_ID, id);
            request.header("traceparent", trace);
            request.header(
                    ServiceRequestProof.TOKEN,
                    ServiceRequestProof.sign(privateKey, keyId, signed, Clock.systemUTC()));
        };
    }
}
