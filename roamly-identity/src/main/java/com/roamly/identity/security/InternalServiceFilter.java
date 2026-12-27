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
                    "identity.consumer.content-profile","identity.admin.verify","identity.admin.summary",
                    "identity.history.read","identity.history.write",
                    "identity.memory.read","identity.memory.express","identity.retention.preview").containsAll(scopes)
                    || (scopes.contains("identity.retention.preview")
                        && (!"roamly-platform".equals(caller) || scopes.size()!=1))
                    || (scopes.stream().anyMatch(scope -> scope.startsWith("identity.memory.") || scope.startsWith("identity.history."))
                        && !"roamly-voice".equals(caller)))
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
        boolean expression = "/internal/v1/memory/expressions".equals(request.getRequestURI());
        boolean memory = expression || "/internal/v1/memory".equals(request.getRequestURI());
        boolean lookup = "/internal/v1/agent-history/lookup".equals(request.getRequestURI());
        boolean history = lookup || "/internal/v1/agent-history/begin".equals(request.getRequestURI())
                || "/internal/v1/agent-history/save".equals(request.getRequestURI());
        boolean hasBody = history || expression;
        int maximum = history ? 65_536 : expression ? 2048 : 0;
        byte[] body = request.getInputStream().readNBytes(maximum + 1);
        String query = request.getQueryString();
        boolean invalidQuery = query != null && (expression || !"GET".equals(request.getMethod())
                || !query.matches("retentionDays=([1-9]|[1-9][0-9]|[12][0-9]{2}|3[0-5][0-9]|36[0-5])"));
        if ((memory || history) && (invalidQuery || request.getHeader("Authorization")==null
                || !request.getHeader("Authorization").startsWith("Bearer ")
                || request.getHeader("TX_XID")!=null || request.getHeader("Idempotency-Key")!=null)
                || (hasBody ? !"POST".equals(request.getMethod()) || body.length==0 || body.length>maximum
                        : !"GET".equals(request.getMethod()) || body.length!=0)) {
            reject(response,403,"SERVICE_SCOPE_DENIED");return;
        }
        var signed=new ServiceRequestProof.Request("roamly-identity",trust.caller(),request.getMethod(),request.getRequestURI(),
            request.getQueryString(),request.getHeader(ServiceRequestProof.REQUEST_ID),request.getHeader("traceparent"),
            request.getHeader("Authorization"),request.getHeader("TX_XID"),request.getHeader("Idempotency-Key"),hasBody ? body : null);
        String nonce=ServiceRequestProof.verify(token,trust.key(),signed,Clock.systemUTC());
        if(nonce==null) { reject(response,401,"INVALID_SERVICE_IDENTITY");return; }
        String path=request.getRequestURI();
        String scope=lookup ? "identity.history.read" : history ? "identity.history.write" :
            expression ? "identity.memory.express" : memory ? "identity.memory.read" :
            path.matches("/internal/v1/agent-retention/[1-9][0-9]{0,2}/[1-9][0-9]{0,2}")
                    && query==null && request.getHeader("Authorization")==null && request.getHeader("TX_XID")==null
                    && request.getHeader("Idempotency-Key")==null ? "identity.retention.preview":
            path.equals("/internal/v1/consumers/session") ? "identity.consumer.verify":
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
        if (expression) request.setAttribute("roamly.memory.body",body);
        if (history) request.setAttribute("roamly.history.body",body);
        chain.doFilter(request,response);
    }

    private void reject(HttpServletResponse response,int status,String code) throws IOException {
        response.setStatus(status);response.setContentType("application/json");response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\""+code+"\",\"message\":\"内部服务请求未通过验证\",\"fieldErrors\":[]}");
    }
}
