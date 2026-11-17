package com.roamly.identity.security;

import com.roamly.infrastructure.security.GatewayAddressProof;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 只接受已验签且未重放的网关客户端地址，直连请求保持自身TCP地址。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class GatewayAddressFilter extends OncePerRequestFilter {
    private final GatewayAddressProof proof;
    private final StringRedisTemplate redis;

    public GatewayAddressFilter(@Value("${ray.gateway.forwarding-key}") String key, StringRedisTemplate redis) {
        this.proof = new GatewayAddressProof(key, Clock.systemUTC());
        this.redis = redis;
    }

    /** 地址证明不参与健康探针和文档资源访问。 */
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/v1/");
    }

    /** 验签及Redis原子去重成功后才暴露可信地址，基础设施故障明确返回503。 */
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                              FilterChain chain) throws ServletException, IOException {
        String address = request.getHeader(GatewayAddressProof.ADDRESS);
        String signature = request.getHeader(GatewayAddressProof.PROOF);
        if (address == null && signature == null) {
            chain.doFilter(request, response);
            return;
        }
        for (String header : new String[]{GatewayAddressProof.ADDRESS, GatewayAddressProof.PROOF,
                GatewayAddressProof.REQUEST_ID}) {
            if (Collections.list(request.getHeaders(header)).size() != 1) {
                reject(response, 401, "INVALID_GATEWAY_PROOF");
                return;
            }
        }
        String nonce = proof.verify(signature, request.getMethod(), request.getRequestURI(), request.getQueryString(),
            address, request.getHeader(GatewayAddressProof.REQUEST_ID), request.getHeader("Authorization"));
        if (nonce == null) {
            reject(response, 401, "INVALID_GATEWAY_PROOF");
            return;
        }
        try {
            // Retain beyond both sides of the timestamp window, including allowed future clock skew.
            if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent("roamly:identity:gateway-proof:" + nonce,
                    "1", Duration.ofSeconds(2 * GatewayAddressProof.WINDOW_SECONDS + 5)))) {
                reject(response, 401, "INVALID_GATEWAY_PROOF");
                return;
            }
        } catch (org.springframework.dao.DataAccessException exception) {
            reject(response, 503, "GATEWAY_PROOF_UNAVAILABLE");
            return;
        }
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override public String getRemoteAddr() { return address; }
            @Override public String getRemoteHost() { return address; }
        }, response);
    }

    private void reject(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"网关请求验证失败\",\"fieldErrors\":[]}");
    }
}
