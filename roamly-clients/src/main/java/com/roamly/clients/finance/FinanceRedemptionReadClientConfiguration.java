package com.roamly.clients.finance;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.*;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** 核销资金查询独立身份签名，禁止重试、写命令和外部认证/事务上下文。 */
public class FinanceRedemptionReadClientConfiguration {
    @Bean Retryer financeRedemptionReadRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level financeRedemptionReadLoggerLevel() { return Logger.Level.NONE; }
    @Bean RequestInterceptor financeRedemptionReadSigner(
            @Value("${ray.internal.finance-redemption-read.caller}") String caller,
            @Value("${ray.internal.finance-redemption-read.key-id}") String keyId,
            @Value("${ray.internal.finance-redemption-read.private-key}") String key) {
        return template -> {
            URI uri = URI.create(template.url());
            if (!"roamly-trade".equals(caller) || !"POST".equals(template.method())
                    || !"/internal/v1/redemptions/financial-contexts".equals(uri.getRawPath()) || uri.getRawQuery()!=null
                    || template.body()==null || template.body().length>16384
                    || header(template,"Authorization")!=null || header(template,"TX_XID")!=null || header(template,"Idempotency-Key")!=null) {
                throw new IllegalArgumentException("Finance redemption read request not allowed");
            }
            String requestId = header(template,ServiceRequestProof.REQUEST_ID),trace = header(template,"traceparent");
            if (requestId==null || trace==null) throw new IllegalArgumentException("Read query context required");
            var signed = new ServiceRequestProof.Request("roamly-finance",caller,"POST",uri.getRawPath(),null,requestId,trace,null,null,null,template.body());
            template.removeHeader(ServiceRequestProof.CALLER); template.removeHeader(ServiceRequestProof.TOKEN);
            template.header(ServiceRequestProof.CALLER,caller);
            template.header(ServiceRequestProof.TOKEN,ServiceRequestProof.sign(key,keyId,signed,Clock.systemUTC()));
        };
    }
    private String header(RequestTemplate template,String name) {
        var values = template.headers().entrySet().stream().filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .flatMap(entry -> entry.getValue().stream()).toList();
        if (values.size()>1) throw new IllegalArgumentException("Ambiguous read query context");
        return values.isEmpty() ? null : values.getFirst();
    }
}
