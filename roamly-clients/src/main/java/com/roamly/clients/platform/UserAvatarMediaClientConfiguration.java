package com.roamly.clients.platform;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.*;
import java.net.URI;
import java.time.Clock;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** 消费者头像独立签名，禁止凭据日志和自动命令重试。 */
public class UserAvatarMediaClientConfiguration {
    static final String PREFIX="/internal/v1/user-avatar-media/binding-";
    static final Set<String> COMMANDS=Set.of(PREFIX+"preparations",PREFIX+"commits",PREFIX+"rollbacks");
    @Bean Retryer userAvatarRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level userAvatarLogLevel() { return Logger.Level.NONE; }
    @Bean RequestInterceptor userAvatarSigner(@Value("${ray.internal.user-avatar.key-id:}") String keyId,
            @Value("${ray.internal.user-avatar.private-key:}") String privateKey) {
        return template->{
            var uri=URI.create(template.url());String path=uri.getRawPath();
            boolean command=COMMANDS.contains(path),snapshot=(PREFIX+"snapshots").equals(path);
            String key=header(template,"Idempotency-Key"),requestId=header(template,ServiceRequestProof.REQUEST_ID),trace=header(template,"traceparent");
            if(!"POST".equals(template.method()) || (!command&&!snapshot) || uri.getRawQuery()!=null || template.body()==null
                    || header(template,"Authorization")!=null || header(template,"TX_XID")!=null
                    || (command&&(key==null||!key.matches("[A-Za-z0-9._:-]{8,128}"))) || (snapshot&&key!=null)
                    || requestId==null || trace==null || keyId.isBlank() || privateKey.isBlank())
                throw new IllegalArgumentException("Independent user avatar request identity required");
            var signed=new ServiceRequestProof.Request("roamly-platform","roamly-identity","POST",path,null,requestId,trace,null,null,key,template.body());
            template.removeHeader(ServiceRequestProof.CALLER);template.removeHeader(ServiceRequestProof.TOKEN);
            template.header(ServiceRequestProof.CALLER,"roamly-identity");
            template.header(ServiceRequestProof.TOKEN,ServiceRequestProof.sign(privateKey,keyId,signed,Clock.systemUTC()));
        };
    }
    private String header(RequestTemplate template,String name) {
        var values=template.headers().entrySet().stream().filter(e->e.getKey().equalsIgnoreCase(name)).flatMap(e->e.getValue().stream()).toList();
        if(values.size()>1) throw new IllegalArgumentException("Ambiguous user avatar context");
        return values.isEmpty()?null:values.getFirst();
    }
}
