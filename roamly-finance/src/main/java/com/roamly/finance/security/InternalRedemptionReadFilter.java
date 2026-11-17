package com.roamly.finance.security;

import com.roamly.finance.repository.FinanceInternalRequestNonceRepository;

import com.roamly.infrastructure.security.ServiceRequestProof;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.time.Clock;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** 核销资金查询使用独立只读公钥与scope，禁止携带用户认证和事务上下文。 */
@Component @Order(Ordered.HIGHEST_PRECEDENCE + 6)
public class InternalRedemptionReadFilter extends OncePerRequestFilter {
    public static final String PATH = "/internal/v1/redemptions/financial-contexts";
    static final String SCOPE = "finance.redemption.read";
    private record Trust(String caller,PublicKey key) {}
    private final Map<String,Trust> keys;
    private final FinanceInternalRequestNonceRepository nonces;

    public InternalRedemptionReadFilter(@Value("${ray.internal.redemption-read-trusted-keys:{}}") String configuration,
            FinanceInternalRequestNonceRepository nonces) {
        this.nonces = nonces;
        var parsed = JsonMapper.builder().build().readTree(configuration);
        if (!parsed.isObject()) throw new IllegalArgumentException("Finance redemption read trust must be an object");
        var values = new HashMap<String,Trust>();
        for (var entry : parsed.properties()) {
            var node = entry.getValue();
            var scopes = node.path("scopes").valueStream().map(value -> value.asString()).toList();
            if (!entry.getKey().matches("[A-Za-z0-9_-]{1,48}") || !"roamly-trade".equals(node.path("caller").asString())
                    || !scopes.equals(List.of(SCOPE))) throw new IllegalArgumentException("Invalid finance redemption read identity");
            values.put(entry.getKey(),new Trust("roamly-trade",ServiceRequestProof.publicKey(node.path("publicKey").asString())));
        }
        keys = Map.copyOf(values);
    }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) { return !PATH.equals(request.getRequestURI()); }

    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)
            throws ServletException,IOException {
        for (String name : List.of(ServiceRequestProof.TOKEN,ServiceRequestProof.CALLER,ServiceRequestProof.REQUEST_ID,"traceparent")) {
            if (Collections.list(request.getHeaders(name)).size()!=1) { reject(response,401,"INVALID_SERVICE_IDENTITY"); return; }
        }
        if (!"POST".equals(request.getMethod()) || request.getQueryString()!=null
                || request.getHeaders("Authorization").hasMoreElements() || request.getHeaders("TX_XID").hasMoreElements()
                || request.getHeaders("Idempotency-Key").hasMoreElements()) { reject(response,403,"SERVICE_SCOPE_DENIED"); return; }
        String token = request.getHeader(ServiceRequestProof.TOKEN);
        String[] parts = token.split("\\.",-1);
        Trust trust = parts.length==5 ? keys.get(parts[1]) : null;
        if (trust==null || !trust.caller().equals(request.getHeader(ServiceRequestProof.CALLER))) {
            reject(response,401,"INVALID_SERVICE_IDENTITY"); return;
        }
        byte[] body = request.getInputStream().readNBytes(16385);
        if (body.length>16384) { reject(response,413,"INTERNAL_REQUEST_TOO_LARGE"); return; }
        var signed = new ServiceRequestProof.Request("roamly-finance",trust.caller(),"POST",PATH,null,
                request.getHeader(ServiceRequestProof.REQUEST_ID),request.getHeader("traceparent"),null,null,null,body);
        String nonce = ServiceRequestProof.verify(token,trust.key(),signed,Clock.systemUTC());
        if (nonce==null) { reject(response,401,"INVALID_SERVICE_IDENTITY"); return; }
        try {
            if (!nonces.claim(trust.caller(),nonce)) { reject(response,401,"SERVICE_REQUEST_REPLAYED"); return; }
        } catch (DataAccessException exception) { reject(response,503,"SERVICE_IDENTITY_UNAVAILABLE"); return; }
        request.setAttribute("roamly.service.caller",trust.caller());
        response.setHeader(ServiceRequestProof.REQUEST_ID,signed.requestId()); response.setHeader("traceparent",signed.traceparent());
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override public ServletInputStream getInputStream() {
                var input = new ByteArrayInputStream(body);
                return new ServletInputStream() {
                    @Override public int read() { return input.read(); }
                    @Override public boolean isFinished() { return input.available()==0; }
                    @Override public boolean isReady() { return true; }
                    @Override public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException("Synchronous query only"); }
                };
            }
            @Override public BufferedReader getReader() { return new BufferedReader(new InputStreamReader(getInputStream(),StandardCharsets.UTF_8)); }
        },response);
    }

    private void reject(HttpServletResponse response,int status,String code) throws IOException {
        response.setStatus(status); response.setContentType("application/json"); response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\""+code+"\",\"message\":\"内部核销资金查询未通过验证\",\"fieldErrors\":[]}");
    }
}
