package com.roamly.identity.config;

import com.roamly.infrastructure.security.ServiceRequestProof;

import feign.Logger;
import feign.RequestInterceptor;
import feign.Retryer;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

import java.time.Clock;
import java.util.UUID;

/** 仅装载到私有 Feign 客户端。禁止重试、请求日志与通用路径签名。 */
public class SubscriptionSigning {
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
            @Value("${WECHAT_FACT_PRIVATE_KEY:}") String privateKey) {
        return request -> {
            String path = request.url();
            var credentials = request.headers().get("Authorization");
            if (!"GET".equals(request.method())
                    || (request.body() != null && request.body().length>0)
                    || credentials != null
                    || !path.matches("/internal/v1/subscriptions/(ORDER|PAY|VOUCHER|REFUND|SUPPORT)/[1-9][0-9]*/[1-9][0-9]*"))
                throw new IllegalArgumentException("Invalid subscription request");
            if (privateKey.isBlank())
                throw new IllegalStateException("Subscription signing disabled");
            String bearer = null;
            String id = UUID.randomUUID().toString();
            String trace =
                    "00-"
                            + id.replace("-", "")
                            + "-"
                            + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
                            + "-01";
            var signed =
                    new ServiceRequestProof.Request(
                            path.contains("/REFUND/") ? "roamly-finance" : path.contains("/SUPPORT/") ? "roamly-support" : "roamly-trade",
                            "roamly-identity",
                            request.method(),
                            path,
                            null,
                            id,
                            trace,
                            bearer,
                            null,
                            null,
                            request.body());
            request.header(ServiceRequestProof.CALLER, "roamly-identity");
            request.header(ServiceRequestProof.REQUEST_ID, id);
            request.header("traceparent", trace);
            request.header(
                    ServiceRequestProof.TOKEN,
                    ServiceRequestProof.sign(privateKey, "sub", signed, Clock.systemUTC()));
        };
    }
}
