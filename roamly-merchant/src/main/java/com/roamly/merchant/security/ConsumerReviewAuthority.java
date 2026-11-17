package com.roamly.merchant.security;

import com.roamly.merchant.exception.BusinessException;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.clients.identity.ConsumerIdentityClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 点评入口只通过identity权威校验消费者，不解析或共享identity会话存储。 */
@Slf4j
@Service
public class ConsumerReviewAuthority {
    private final ConsumerIdentityClient identity;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public ConsumerReviewAuthority(ConsumerIdentityClient identity, HttpServletRequest request) {
        this.identity = identity;
        this.request = request;
    }

    /** 写请求必须存在唯一Bearer并实时通过identity校验。 */
    public ConsumerSummary require() {
        String bearer = bearer(request, true);
        return session(request, bearer);
    }

    /** 公开列表无Bearer时保持匿名；携带Bearer时必须有效，供editable计算。 */
    public ConsumerSummary optional() {
        String bearer = bearer(request, false);
        return bearer == null ? null : session(request, bearer);
    }

    /** 作者展示只读取identity最小摘要，不返回或缓存安全字段。 */
    public ConsumerSummary summary(String userId) {
        var context = AdminAuthorityService.context(request);
        try {
            return identity.summary(userId, context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            if (exception.status() == 404) return null;
            log.warn("[商户点评身份] identity摘要调用失败，status={}", exception.status());
            throw new BusinessException(503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE", "消费者认证服务暂不可用");
        }
    }

    private ConsumerSummary session(HttpServletRequest request, String bearer) {
        var context = AdminAuthorityService.context(request);
        try {
            return identity.session(bearer, context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            if (exception.status() == 401 && code.equals("UNAUTHORIZED")) {
                throw new BusinessException(401, code, "登录已失效，请重新登录");
            }
            log.warn("[商户点评身份] identity会话调用失败，status={}", exception.status());
            throw new BusinessException(503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE", "消费者认证服务暂不可用");
        }
    }

    private String bearer(HttpServletRequest request, boolean required) {
        var values = Collections.list(request.getHeaders("Authorization"));
        if (values.isEmpty() && !required) return null;
        if (values.size() != 1 || !values.getFirst().startsWith("Bearer ") || values.getFirst().length() <= 7) {
            throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
        }
        return values.getFirst();
    }

    private String reviewedCode(FeignException exception) {
        try { return json.readTree(exception.contentUTF8()).path("code").asString(); }
        catch (RuntimeException ignored) { return ""; }
    }
}
