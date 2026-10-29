package com.roamly.clients;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** 仅作用于审计客户端的签名、禁用重试与脱敏日志配置，不参与全局组件扫描。 */
public class PlatformAuditClientConfiguration {
    /** HTTP失败交给编排方处理；命令重试须采用独立业务幂等协议。 */
    @Bean public Retryer auditRetryer() { return Retryer.NEVER_RETRY; }
    /** 不记录Bearer、服务签名或正文。 */
    @Bean public Logger.Level auditLoggerLevel() { return Logger.Level.NONE; }
    /** 对实际编码后的路径和上下文逐请求签名，不转发入口服务凭据。 */
    @Bean public RequestInterceptor auditSigner(@Value("${ray.internal.audit.caller:${ray.internal.caller}}") String caller,
            @Value("${ray.internal.audit.key-id:${ray.internal.key-id}}") String keyId,
            @Value("${ray.internal.audit.private-key:${ray.internal.private-key}}") String key) {
        return template->{
            URI uri=URI.create(template.url());
            if(!uri.getRawPath().equals("/internal/v1/audit-logs") || !template.method().equals("POST") || uri.getRawQuery()!=null)
                throw new IllegalArgumentException("Audit client path not allowed");
            String id=header(template,ServiceRequestProof.REQUEST_ID),trace=header(template,"traceparent");
            if(id==null || trace==null) throw new IllegalArgumentException("Internal request requires request ID and trace context");
            var request=new ServiceRequestProof.Request("roamly-platform",caller,template.method(),uri.getRawPath(),uri.getRawQuery(),
                id,trace,header(template,"Authorization"),header(template,"TX_XID"),header(template,"Idempotency-Key"),template.body());
            template.removeHeader(ServiceRequestProof.CALLER);template.removeHeader(ServiceRequestProof.TOKEN);
            template.header(ServiceRequestProof.CALLER,caller);
            template.header(ServiceRequestProof.TOKEN,ServiceRequestProof.sign(key,keyId,request,Clock.systemUTC()));
            template.header("X-Roamly-Signed-Body-Digest", digest(template.body()));
            template.header("X-Roamly-Signed-Context-Digest", digest((id+"\n"+traceIdentity(trace)
                    +"\n"+header(template,"Idempotency-Key")).getBytes(StandardCharsets.UTF_8)));
        };
    }
    private String traceIdentity(String trace) {
        String[] fields=trace.split("-",-1);
        return fields.length==4 ? fields[0]+"-"+fields[1]+"-"+fields[3] : trace;
    }
    private String digest(byte[] value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
        catch(NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
    private String header(RequestTemplate template,String name) {
        var values=template.headers().entrySet().stream().filter(e->e.getKey().equalsIgnoreCase(name)).map(Map.Entry::getValue).findFirst().orElse(List.of());
        if(values.size()>1) throw new IllegalArgumentException("Ambiguous internal context");
        return values.isEmpty() ? null:values.iterator().next();
    }
}
