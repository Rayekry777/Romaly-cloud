package com.roamly.platform.security;

import com.roamly.platform.repository.InternalRequestNonceRepository;

import com.roamly.infrastructure.security.ServiceRequestProof;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.time.Clock;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** 仅拥有消费者头像路由，独立scope与正文签名，不扩大既有媒体权限。 */
@Component @Order(Ordered.HIGHEST_PRECEDENCE+8)
@ConditionalOnProperty(prefix="ray.storage",name="enabled",havingValue="true")
public class InternalUserAvatarFilter extends OncePerRequestFilter {
    private static final String PREFIX="/internal/v1/user-avatar-media/";
    public static final String VERIFIED="roamly.user-avatar.verified-path";
    public static final String PREPARE=PREFIX+"binding-preparations",COMMIT=PREFIX+"binding-commits",ROLLBACK=PREFIX+"binding-rollbacks",SNAPSHOT=PREFIX+"binding-snapshots";
    static final Set<String> PATHS=Set.of(PREPARE,COMMIT,ROLLBACK,SNAPSHOT);
    private final Map<String,PublicKey> keys;
    private final InternalRequestNonceRepository nonces;
    public InternalUserAvatarFilter(@Value("${ray.internal.user-avatar-trusted-keys:{}}") String configuration,InternalRequestNonceRepository nonces) {
        this.nonces=nonces;var root=JsonMapper.builder().build().readTree(configuration);
        if(!root.isObject()) throw new IllegalArgumentException("Avatar trust must be an object");
        var trust=new HashMap<String,PublicKey>();
        for(var entry:root.properties()) {
            var value=entry.getValue();
            if(!entry.getKey().matches("[A-Za-z0-9_-]{1,48}") || !"roamly-identity".equals(value.path("caller").asString())
                    || !value.path("scopes").valueStream().map(v->v.asString()).toList().equals(List.of("platform.media.user-avatar")))
                throw new IllegalArgumentException("Invalid user avatar scope");
            trust.put(entry.getKey(),ServiceRequestProof.publicKey(value.path("publicKey").asString()));
        }
        keys=Map.copyOf(trust);
    }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) { return !request.getRequestURI().startsWith(PREFIX); }
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain) throws IOException,ServletException {
        for(String header:List.of(ServiceRequestProof.TOKEN,ServiceRequestProof.CALLER,ServiceRequestProof.REQUEST_ID,"traceparent"))
            if(Collections.list(request.getHeaders(header)).size()!=1) { reject(response,401,"INVALID_SERVICE_IDENTITY");return; }
        String path=request.getRequestURI();boolean command=!SNAPSHOT.equals(path);
        var keyValues=Collections.list(request.getHeaders("Idempotency-Key"));
        if((command&&keyValues.size()!=1)||(!command&&!keyValues.isEmpty())) { reject(response,400,"INVALID_IDEMPOTENCY_KEY");return; }
        if(!PATHS.contains(path)||!"POST".equals(request.getMethod())||request.getQueryString()!=null
                ||request.getHeaders("Authorization").hasMoreElements()||request.getHeaders("TX_XID").hasMoreElements()) {
            reject(response,403,"SERVICE_SCOPE_DENIED");return;
        }
        String key=command?keyValues.getFirst():null;
        if(command&&!key.matches("[A-Za-z0-9._:-]{8,128}")) { reject(response,400,"INVALID_IDEMPOTENCY_KEY");return; }
        String token=request.getHeader(ServiceRequestProof.TOKEN);String[] parts=token.split("\\.",-1);
        PublicKey trusted=parts.length==5?keys.get(parts[1]):null;
        if(trusted==null||!"roamly-identity".equals(request.getHeader(ServiceRequestProof.CALLER))) { reject(response,401,"INVALID_SERVICE_IDENTITY");return; }
        byte[] body=request.getInputStream().readNBytes(8193);
        if(body.length>8192) { reject(response,413,"MEDIA_COMMAND_TOO_LARGE");return; }
        var signed=new ServiceRequestProof.Request("roamly-platform","roamly-identity","POST",path,null,
                request.getHeader(ServiceRequestProof.REQUEST_ID),request.getHeader("traceparent"),null,null,key,body);
        String nonce=ServiceRequestProof.verify(token,trusted,signed,Clock.systemUTC());
        if(nonce==null) { reject(response,401,"INVALID_SERVICE_IDENTITY");return; }
        try { if(!nonces.claim("roamly-identity",nonce)) { reject(response,401,"SERVICE_REQUEST_REPLAYED");return; } }
        catch(DataAccessException unavailable) { reject(response,503,"SERVICE_IDENTITY_UNAVAILABLE");return; }
        request.setAttribute(VERIFIED,path);response.setHeader(ServiceRequestProof.REQUEST_ID,signed.requestId());response.setHeader("traceparent",signed.traceparent());
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override public ServletInputStream getInputStream() {
                var input=new ByteArrayInputStream(body);
                return new ServletInputStream() {
                    @Override public int read() { return input.read(); }
                    @Override public boolean isFinished() { return input.available()==0; }
                    @Override public boolean isReady() { return true; }
                    @Override public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException("Synchronous avatar command"); }
                };
            }
            @Override public BufferedReader getReader() { return new BufferedReader(new InputStreamReader(getInputStream(),StandardCharsets.UTF_8)); }
        },response);
    }
    private void reject(HttpServletResponse response,int status,String code) throws IOException {
        response.setStatus(status);response.setContentType("application/json");response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\""+code+"\",\"message\":\"内部头像请求未通过验证\",\"fieldErrors\":[]}");
    }
}
