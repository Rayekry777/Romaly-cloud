package com.roamly.platform;

import com.roamly.infrastructure.security.ServiceRequestProof;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** 独立服务签名绑定实际正文、幂等键和上下文；只开放审计追加路径。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE+10)
public class InternalAuditFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(InternalAuditFilter.class);
    static final String PATH="/internal/v1/audit-logs";
    private record Trust(String caller,PublicKey key,Set<String> scopes) {}
    private final Map<String,Trust> keys;
    private final InternalRequestNonceRepository nonces;
    public InternalAuditFilter(@Value("${ray.internal.audit-trusted-keys}") String configuration,InternalRequestNonceRepository nonces) {
        this.nonces=nonces;
        var parsed=JsonMapper.builder().build().readTree(configuration);
        if(!parsed.isObject()) throw new IllegalArgumentException("Trusted audit keys must be an object");
        var map=new HashMap<String,Trust>();
        for(var entry:parsed.properties()) {
            var value=entry.getValue();String caller=value.path("caller").asString();
            if(!entry.getKey().matches("[A-Za-z0-9_-]{1,48}") || !caller.matches("roamly-[a-z-]{1,32}"))
                throw new IllegalArgumentException("Invalid audit service identity");
            var scopes=new HashSet<String>();value.path("scopes").forEach(s->scopes.add(s.asString()));
            if(!Set.of("platform.audit.identity","platform.audit.merchant","platform.audit.support").containsAll(scopes)) throw new IllegalArgumentException("Unknown audit scope");
            map.put(entry.getKey(),new Trust(caller,ServiceRequestProof.publicKey(value.path("publicKey").asString()),Set.copyOf(scopes)));
        }
        keys=Map.copyOf(map);
    }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) { return !PATH.equals(request.getRequestURI()); }
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain) throws ServletException,IOException {
        if(!PATH.equals(request.getRequestURI())) { reject(response,404,"NOT_FOUND");return; }
        for(String name:List.of(ServiceRequestProof.TOKEN,ServiceRequestProof.CALLER,ServiceRequestProof.REQUEST_ID,"traceparent","Idempotency-Key")) {
            int count=Collections.list(request.getHeaders(name)).size();
            if(count!=1) {
                log.warn("[内部审计门禁] 请求头基数异常，header={}，count={}", name, count);
                reject(response,401,"INVALID_SERVICE_IDENTITY");return;
            }
        }
        if(request.getHeader("Authorization")!=null || request.getHeader("TX_XID")!=null || request.getQueryString()!=null
                || !"POST".equals(request.getMethod())) { reject(response,403,"SERVICE_SCOPE_DENIED");return; }
        String token=request.getHeader(ServiceRequestProof.TOKEN);
        String[] fields=token.split("\\.",-1);Trust trust=fields.length==5?keys.get(fields[1]):null;
        if(trust==null || !trust.caller().equals(request.getHeader(ServiceRequestProof.CALLER))) {
            log.warn("[内部审计门禁] 未识别签名密钥或调用方");
            reject(response,401,"INVALID_SERVICE_IDENTITY");return;
        }
        byte[] body=request.getInputStream().readNBytes(16385);
        if(body.length>16384) { reject(response,413,"AUDIT_REQUEST_TOO_LARGE");return; }
        var signed=new ServiceRequestProof.Request("roamly-platform",trust.caller(),request.getMethod(),request.getRequestURI(),null,
            request.getHeader(ServiceRequestProof.REQUEST_ID),request.getHeader("traceparent"),null,null,request.getHeader("Idempotency-Key"),body);
        String nonce=ServiceRequestProof.verify(token,trust.key(),signed,Clock.systemUTC());
        if(nonce==null) {
            String trace=request.getHeader("traceparent");
            String[] traceFields=trace==null ? new String[0] : trace.split("-",-1);
            String traceIdentity=traceFields.length==4
                    ? traceFields[0]+"-"+traceFields[1]+"-"+traceFields[3] : String.valueOf(trace);
            String context=request.getHeader(ServiceRequestProof.REQUEST_ID)+"\n"+traceIdentity+"\n"
                    +request.getHeader("Idempotency-Key");
            boolean bodyMatches=digest(body).equals(request.getHeader("X-Roamly-Signed-Body-Digest"));
            boolean contextMatches=digest(context.getBytes(StandardCharsets.UTF_8))
                    .equals(request.getHeader("X-Roamly-Signed-Context-Digest"));
            String eventTrace="";
            try { eventTrace=JsonMapper.builder().build().readTree(body).path("traceId").asString(); }
            catch(RuntimeException ignored) { /* 仅用于非敏感诊断，不改变拒绝结果。 */ }
            boolean requestIdMatchesEvent=eventTrace.equals(request.getHeader(ServiceRequestProof.REQUEST_ID));
            boolean idempotencyMatchesEvent=eventTrace.equals(request.getHeader("Idempotency-Key"));
            log.warn("[内部审计门禁] 签名校验失败，traceFlags={}，bodyMatches={}，contextMatches={}，"
                            + "requestIdMatchesEvent={}，idempotencyMatchesEvent={}",
                    trace!=null && trace.length()==55 ? trace.substring(53) : "INVALID",
                    bodyMatches,contextMatches,requestIdMatchesEvent,idempotencyMatchesEvent);
            reject(response,401,"INVALID_SERVICE_IDENTITY");return;
        }
        String requiredScope=switch(trust.caller()) {
            case "roamly-merchant" -> "platform.audit.merchant";
            case "roamly-support" -> "platform.audit.support";
            default -> "platform.audit.identity";
        };
        if(!trust.scopes().contains(requiredScope)) { reject(response,403,"SERVICE_SCOPE_DENIED");return; }
        if(!signed.idempotencyKey().matches("[A-Za-z0-9._:-]{8,128}")) { reject(response,400,"INVALID_IDEMPOTENCY_KEY");return; }
        try { if(!nonces.claim(trust.caller(),nonce)) { reject(response,401,"SERVICE_REQUEST_REPLAYED");return; } }
        catch(DataAccessException exception) { reject(response,503,"SERVICE_IDENTITY_UNAVAILABLE");return; }
        request.setAttribute("roamly.service.caller",trust.caller());
        response.setHeader(ServiceRequestProof.REQUEST_ID,signed.requestId());response.setHeader("traceparent",signed.traceparent());
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override public ServletInputStream getInputStream() {
                var input=new ByteArrayInputStream(body);
                return new ServletInputStream() {
                    @Override public int read() { return input.read(); }
                    @Override public boolean isFinished() { return input.available()==0; }
                    @Override public boolean isReady() { return true; }
                    @Override public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException("Synchronous audit command only"); }
                };
            }
            @Override public BufferedReader getReader() { return new BufferedReader(new InputStreamReader(getInputStream(),java.nio.charset.StandardCharsets.UTF_8)); }
        },response);
    }
    private void reject(HttpServletResponse response,int status,String code) throws IOException {
        log.warn("[内部审计门禁] 请求被拒绝，status={}，code={}", status, code);
        response.setStatus(status);response.setContentType("application/json");response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\""+code+"\",\"message\":\"内部审计请求未通过验证\",\"fieldErrors\":[]}");
    }
    private String digest(byte[] value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
        catch(NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
}
