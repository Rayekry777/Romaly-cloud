package com.roamly.content.security;

import com.roamly.content.repository.ProfileCountsNonceRepository;

import com.roamly.infrastructure.security.ServiceRequestProof;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.security.PublicKey;
import java.time.Clock;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** 资料专用只读服务身份，独立scope并拒绝用户认证、事务与正文。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 6)
public class InternalProfileCountsFilter extends OncePerRequestFilter {
    static final Pattern PATH = Pattern.compile("/internal/v1/users/[1-9][0-9]*/profile-counts");
    static final Pattern ROUTE = Pattern.compile("/internal/v1/users/[^/]+/profile-counts");
    public static final String VERIFIED_PATH = "roamly.profile-counts.verified-path";
    static final String SCOPE = "content.user-profile.read";
    private final Map<String,PublicKey> keys;
    private final ProfileCountsNonceRepository nonces;
    public InternalProfileCountsFilter(@Value("${ray.internal.profile-counts-trusted-keys:{}}") String configuration,
            ProfileCountsNonceRepository nonces) {
        this.nonces=nonces;
        var parsed=JsonMapper.builder().build().readTree(configuration);
        if (!parsed.isObject()) throw new IllegalArgumentException("Profile trust must be an object");
        var values=new HashMap<String,PublicKey>();
        for (var entry:parsed.properties()) {
            var node=entry.getValue();
            var scopes=node.path("scopes").valueStream().map(v -> v.asString()).toList();
            if (!entry.getKey().matches("[A-Za-z0-9_-]{1,48}") || !"roamly-identity".equals(node.path("caller").asString())
                    || !scopes.equals(List.of(SCOPE))) throw new IllegalArgumentException("Invalid profile identity");
            values.put(entry.getKey(),ServiceRequestProof.publicKey(node.path("publicKey").asString()));
        }
        keys=Map.copyOf(values);
    }
    /** 只拥有资料统计路径，其他内部能力继续交给各自门禁。 */
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !ROUTE.matcher(request.getRequestURI()).matches();
    }
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)
            throws ServletException,IOException {
        for (String name:List.of(ServiceRequestProof.TOKEN,ServiceRequestProof.CALLER,ServiceRequestProof.REQUEST_ID,"traceparent")) {
            if (Collections.list(request.getHeaders(name)).size()!=1) { reject(response,401,"INVALID_SERVICE_IDENTITY"); return; }
        }
        if (!PATH.matcher(request.getRequestURI()).matches() || !"GET".equals(request.getMethod()) || request.getQueryString()!=null
                || request.getHeaders("Authorization").hasMoreElements() || request.getHeaders("TX_XID").hasMoreElements()
                || request.getHeaders("Idempotency-Key").hasMoreElements() || request.getInputStream().read()!=-1) {
            reject(response,403,"SERVICE_SCOPE_DENIED"); return;
        }
        String token=request.getHeader(ServiceRequestProof.TOKEN);
        String[] parts=token.split("\\.",-1);
        PublicKey key=parts.length==5 ? keys.get(parts[1]) : null;
        if (key==null || !"roamly-identity".equals(request.getHeader(ServiceRequestProof.CALLER))) { reject(response,401,"INVALID_SERVICE_IDENTITY"); return; }
        var signed=new ServiceRequestProof.Request("roamly-content","roamly-identity","GET",request.getRequestURI(),null,
                request.getHeader(ServiceRequestProof.REQUEST_ID),request.getHeader("traceparent"),null,null,null,null);
        String nonce=ServiceRequestProof.verify(token,key,signed,Clock.systemUTC());
        if (nonce==null) { reject(response,401,"INVALID_SERVICE_IDENTITY"); return; }
        try {
            if (!nonces.claim("roamly-identity",nonce)) { reject(response,401,"SERVICE_REQUEST_REPLAYED"); return; }
        } catch (DataAccessException unavailable) { reject(response,503,"SERVICE_IDENTITY_UNAVAILABLE"); return; }
        response.setHeader(ServiceRequestProof.REQUEST_ID,signed.requestId()); response.setHeader("traceparent",signed.traceparent());
        request.setAttribute(VERIFIED_PATH,request.getRequestURI());
        chain.doFilter(request,response);
    }
    private void reject(HttpServletResponse response,int status,String code) throws IOException {
        response.setStatus(status); response.setContentType("application/json"); response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\""+code+"\",\"message\":\"内部资料查询未通过验证\",\"fieldErrors\":[]}");
    }
}
