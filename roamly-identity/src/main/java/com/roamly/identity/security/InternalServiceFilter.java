package com.roamly.identity.security;

import com.roamly.infrastructure.security.ServiceRequestProof;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.security.PublicKey;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** 内部只读接口的独立服务身份门禁，逐调用方校验签名、权限及防重放。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE+10)
public class InternalServiceFilter extends OncePerRequestFilter {
    private record Trust(String caller,PublicKey key,Set<String> scopes) {}
    private final Map<String,Trust> keys;
    private final StringRedisTemplate redis;

    public InternalServiceFilter(@Value("${ray.internal.trusted-keys}") String configuration,StringRedisTemplate redis) {
        this.redis=redis;
        var parsed=JsonMapper.builder().build().readTree(configuration);
        if(!parsed.isObject() || parsed.size()==0) throw new IllegalArgumentException("At least one trusted service key is required");
        var map=new HashMap<String,Trust>();
        for(var entry:parsed.properties()) {
            var value=entry.getValue();
            String caller=value.path("caller").asString();
            if(!entry.getKey().matches("[A-Za-z0-9_-]{1,48}") || !caller.matches("roamly-[a-z-]{1,32}"))
                throw new IllegalArgumentException("Invalid trusted service identity");
            var scopes=new HashSet<String>();value.path("scopes").forEach(scope->scopes.add(scope.asString()));
            if(scopes.isEmpty() || !Set.of("identity.consumer.verify","identity.consumer.summary",
                    "identity.consumer.content-profile","identity.admin.verify","identity.admin.summary").containsAll(scopes))
                throw new IllegalArgumentException("Invalid internal scope");
            map.put(entry.getKey(),new Trust(caller,ServiceRequestProof.publicKey(value.path("publicKey").asString()),Set.copyOf(scopes)));
        }
        keys=Map.copyOf(map);
    }

    /** 整个internal命名空间都受保护，未声明的路径不授予默认权限。 */
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/internal");
    }

    /** 服务认证先于用户认证，可信服务也必须单独检查操作权限。 */
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)
            throws ServletException,IOException {
        String token=request.getHeader(ServiceRequestProof.TOKEN);
        for(String name:List.of(ServiceRequestProof.TOKEN,ServiceRequestProof.CALLER,ServiceRequestProof.REQUEST_ID,"traceparent"))
            if(Collections.list(request.getHeaders(name)).size()!=1) { reject(response,401,"INVALID_SERVICE_IDENTITY");return; }
        for(String name:List.of("Authorization","TX_XID","Idempotency-Key"))
            if(Collections.list(request.getHeaders(name)).size()>1) { reject(response,401,"INVALID_SERVICE_IDENTITY");return; }
        String[] fields=token.split("\\.",-1);
        Trust trust=fields.length==5 ? keys.get(fields[1]):null;
        if(trust==null || !trust.caller().equals(request.getHeader(ServiceRequestProof.CALLER))) {
            reject(response,401,"INVALID_SERVICE_IDENTITY");return;
        }
        // These initial capabilities are GET-only queries. Commands require a separate body/idempotency contract.
        if(!request.getMethod().equals("GET") || request.getInputStream().read()!=-1) {
            reject(response,403,"SERVICE_SCOPE_DENIED");return;
        }
        var signed=new ServiceRequestProof.Request("roamly-identity",trust.caller(),request.getMethod(),request.getRequestURI(),
            request.getQueryString(),request.getHeader(ServiceRequestProof.REQUEST_ID),request.getHeader("traceparent"),
            request.getHeader("Authorization"),request.getHeader("TX_XID"),request.getHeader("Idempotency-Key"),null);
        String nonce=ServiceRequestProof.verify(token,trust.key(),signed,Clock.systemUTC());
        if(nonce==null) { reject(response,401,"INVALID_SERVICE_IDENTITY");return; }
        String path=request.getRequestURI();
        String scope=path.equals("/internal/v1/consumers/session") ? "identity.consumer.verify":
            path.equals("/internal/v1/admins/session") ? "identity.admin.verify":
            path.matches("/internal/v1/admins/[1-9][0-9]*/authority") ? "identity.admin.verify":
            path.matches("/internal/v1/admins/[1-9][0-9]*") ? "identity.admin.summary":
            path.matches("/internal/v1/consumers/[1-9][0-9]*/content-profile")
                    ? "identity.consumer.content-profile":
            path.matches("/internal/v1/consumers/[1-9][0-9]*") ? "identity.consumer.summary":null;
        if(scope==null || !trust.scopes().contains(scope)) { reject(response,403,"SERVICE_SCOPE_DENIED");return; }
        if((scope.equals("identity.admin.summary") || scope.equals("identity.consumer.content-profile")
                || path.endsWith("/authority"))
                && request.getHeader("Authorization")!=null) {
            reject(response,403,"SERVICE_SCOPE_DENIED");return;
        }
        try {
            if(!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent("roamly:identity:service-nonce:"+trust.caller()+":"+nonce,
                    "1",Duration.ofSeconds(65)))) { reject(response,401,"SERVICE_REQUEST_REPLAYED");return; }
        } catch(org.springframework.dao.DataAccessException exception) { reject(response,503,"SERVICE_IDENTITY_UNAVAILABLE");return; }
        response.setHeader(ServiceRequestProof.REQUEST_ID,signed.requestId());
        response.setHeader("traceparent",signed.traceparent());
        request.setAttribute("roamly.service.caller",trust.caller());
        chain.doFilter(request,response);
    }

    private void reject(HttpServletResponse response,int status,String code) throws IOException {
        response.setStatus(status);response.setContentType("application/json");response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\""+code+"\",\"message\":\"内部服务请求未通过验证\",\"fieldErrors\":[]}");
    }
}
