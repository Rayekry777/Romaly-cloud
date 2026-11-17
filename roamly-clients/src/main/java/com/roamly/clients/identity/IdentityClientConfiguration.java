package com.roamly.clients.identity;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.*;
import java.net.URI;
import java.time.Clock;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** 仅作用于identity客户端的签名、禁用重试与脱敏日志配置，不参与全局组件扫描。 */
public class IdentityClientConfiguration {
    /** HTTP失败交给编排方处理；命令重试须采用独立业务幂等协议。 */
    @Bean public Retryer identityRetryer() { return Retryer.NEVER_RETRY; }
    /** 不记录Bearer、服务签名或正文。 */
    @Bean public Logger.Level identityLoggerLevel() { return Logger.Level.NONE; }
    /** 对实际编码后的路径和上下文逐请求签名，不转发入口服务凭据。 */
    @Bean public RequestInterceptor identitySigner(@Value("${ray.internal.identity.caller:${ray.internal.caller}}") String caller,
            @Value("${ray.internal.identity.key-id:${ray.internal.key-id}}") String keyId,
            @Value("${ray.internal.identity.private-key:${ray.internal.private-key}}") String key) {
        return template->{
            URI uri=URI.create(template.url());
            if(!uri.getRawPath().startsWith("/internal/v1/consumers/")
                    && !uri.getRawPath().equals("/internal/v1/admins/session")
                    && !uri.getRawPath().matches("/internal/v1/admins/[1-9][0-9]*/authority")
                    && !uri.getRawPath().matches("/internal/v1/admins/[1-9][0-9]*"))
                throw new IllegalArgumentException("Identity client path not allowed");
            String id=header(template,ServiceRequestProof.REQUEST_ID),trace=header(template,"traceparent");
            if(id==null || trace==null) throw new IllegalArgumentException("Internal request requires request ID and trace context");
            var request=new ServiceRequestProof.Request("roamly-identity",caller,template.method(),uri.getRawPath(),uri.getRawQuery(),
                id,trace,header(template,"Authorization"),header(template,"TX_XID"),header(template,"Idempotency-Key"),template.body());
            template.removeHeader(ServiceRequestProof.CALLER);template.removeHeader(ServiceRequestProof.TOKEN);
            template.header(ServiceRequestProof.CALLER,caller);
            template.header(ServiceRequestProof.TOKEN,ServiceRequestProof.sign(key,keyId,request,Clock.systemUTC()));
        };
    }
    private String header(RequestTemplate template,String name) {
        var values=template.headers().entrySet().stream().filter(e->e.getKey().equalsIgnoreCase(name)).map(Map.Entry::getValue).findFirst().orElse(List.of());
        if(values.size()>1) throw new IllegalArgumentException("Ambiguous internal context");
        return values.isEmpty() ? null:values.iterator().next();
    }
}
