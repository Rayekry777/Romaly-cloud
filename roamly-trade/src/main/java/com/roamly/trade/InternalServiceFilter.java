package com.roamly.trade;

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

/** 对trade内部接口执行调用方、签名、范围和nonce防重放校验。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE+10)
public class InternalServiceFilter extends OncePerRequestFilter {
    private static final String ELIGIBILITY_SCOPE = "trade.consumption-eligibility.read";
    private static final String PRODUCT_ORDER_SCOPE = "trade.product-order.read";
    private record Trust(String caller,PublicKey key,Set<String> scopes) {}
    private final Map<String,Trust> keys;private final StringRedisTemplate redis;
    public InternalServiceFilter(@Value("${ray.internal.trusted-keys}") String value,StringRedisTemplate redis) {
        this.redis=redis;var parsed=JsonMapper.builder().build().readTree(value);var map=new HashMap<String,Trust>();
        if(!parsed.isObject()||parsed.size()==0) throw new IllegalArgumentException("At least one trusted service key is required");
        for(var entry:parsed.properties()) {
            var node=entry.getValue();var scopes=new HashSet<String>();node.path("scopes").forEach(v->scopes.add(v.asString()));
            String caller=node.path("caller").asString();
            boolean merchant = caller.equals("roamly-merchant") && scopes.equals(Set.of(ELIGIBILITY_SCOPE));
            boolean product = caller.equals("roamly-product") && scopes.equals(Set.of(PRODUCT_ORDER_SCOPE));
            if(!entry.getKey().matches("[A-Za-z0-9_-]{1,48}")||!merchant&&!product)
                throw new IllegalArgumentException("Invalid trade service identity");
            map.put(entry.getKey(),new Trust(caller,ServiceRequestProof.publicKey(node.path("publicKey").asString()),Set.copyOf(scopes)));
        } keys=Map.copyOf(map);
    }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) { return !request.getRequestURI().startsWith("/internal"); }
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)
            throws ServletException,IOException {
        String token=request.getHeader(ServiceRequestProof.TOKEN);
        for(String name:List.of(ServiceRequestProof.TOKEN,ServiceRequestProof.CALLER,ServiceRequestProof.REQUEST_ID,"traceparent"))
            if(Collections.list(request.getHeaders(name)).size()!=1) { reject(response,401,"INVALID_SERVICE_IDENTITY");return; }
        response.setHeader(ServiceRequestProof.REQUEST_ID,request.getHeader(ServiceRequestProof.REQUEST_ID));
        response.setHeader("traceparent",request.getHeader("traceparent"));
        if(!request.getMethod().equals("GET")||request.getInputStream().read()!=-1
                ||hasAny(request,"Authorization","TX_XID","Idempotency-Key")) {
            reject(response,403,"SERVICE_SCOPE_DENIED");return;
        }
        String[] fields=token.split("\\.",-1);Trust trust=fields.length==5?keys.get(fields[1]):null;
        if(trust==null||!trust.caller().equals(request.getHeader(ServiceRequestProof.CALLER))) { reject(response,401,"INVALID_SERVICE_IDENTITY");return; }
        var signed=new ServiceRequestProof.Request("roamly-trade",trust.caller(),request.getMethod(),request.getRequestURI(),
            request.getQueryString(),request.getHeader(ServiceRequestProof.REQUEST_ID),request.getHeader("traceparent"),null,null,null,null);
        String nonce=ServiceRequestProof.verify(token,trust.key(),signed,Clock.systemUTC());
        String path=request.getRequestURI();
        if(nonce==null) { reject(response,401,"INVALID_SERVICE_IDENTITY");return; }
        boolean eligibility = path.matches(
                "/internal/v1/consumption-eligibility/users/[1-9][0-9]*/shops/[1-9][0-9]*")
                && trust.caller().equals("roamly-merchant") && trust.scopes().contains(ELIGIBILITY_SCOPE);
        boolean productOrder = path.matches("/internal/v1/products/[1-9][0-9]*/order-existence")
                && trust.caller().equals("roamly-product") && trust.scopes().contains(PRODUCT_ORDER_SCOPE);
        if(!eligibility&&!productOrder) { reject(response,403,"SERVICE_SCOPE_DENIED");return; }
        try { if(!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent("roamly:trade:service-nonce:"+nonce,"1",Duration.ofSeconds(65)))) {
            reject(response,401,"SERVICE_REQUEST_REPLAYED");return; }
        } catch(org.springframework.dao.DataAccessException exception) { reject(response,503,"SERVICE_IDENTITY_UNAVAILABLE");return; }
        chain.doFilter(request,response);
    }
    private boolean hasAny(HttpServletRequest request,String... names) {
        return Arrays.stream(names).anyMatch(name->request.getHeaders(name).hasMoreElements());
    }
    private void reject(HttpServletResponse response,int status,String code)throws IOException {
        response.setStatus(status);response.setContentType("application/json");response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\""+code+"\",\"message\":\"内部服务请求未通过验证\",\"fieldErrors\":[]}");
    }
}
