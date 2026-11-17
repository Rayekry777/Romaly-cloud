package com.roamly.content.security;

import com.roamly.content.exception.BusinessException;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.identity.ConsumerContentProfile;
import com.roamly.clients.identity.ConsumerIdentityClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** Resolves optional or required consumer identity through identity's authoritative session endpoint. */
@Slf4j
@Service
public class ContentConsumerAuthority {
    private final ConsumerIdentityClient identity;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public ContentConsumerAuthority(ConsumerIdentityClient identity, HttpServletRequest request) {
        this.identity = identity;
        this.request = request;
    }

    /** Returns no identity for an anonymous request and validates any supplied Bearer. */
    public ConsumerSummary optional() {
        String bearer = bearer(false);
        return bearer == null ? null : session(bearer);
    }

    /** Requires a valid current consumer session. */
    public ConsumerSummary require() {
        return session(bearer(true));
    }

    /** Reads a controlled public summary without propagating the external Bearer credential. */
    public ConsumerSummary summary(Long userId) {
        Context context = context();
        try {
            return identity.summary(userId.toString(), context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            if (exception.status() == 404 && "USER_NOT_FOUND".equals(code)) {
                throw BusinessException.notFound("USER_NOT_FOUND", "用户不存在");
            }
            log.warn("[内容身份] identity摘要调用失败，status={}", exception.status());
            throw new BusinessException(503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE", "消费者认证服务暂不可用");
        }
    }

    /** 读取动态发布位置所需的当前城市，不传播入口Bearer。 */
    public ConsumerContentProfile contentProfile(Long userId) {
        Context context = context();
        try {
            return identity.contentProfile(userId.toString(), context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            if (exception.status() == 404 && "USER_NOT_FOUND".equals(code)) {
                throw BusinessException.notFound("USER_NOT_FOUND", "用户不存在");
            }
            log.warn("[内容身份] identity发布资料调用失败，status={}", exception.status());
            throw new BusinessException(503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE", "消费者认证服务暂不可用");
        }
    }

    private ConsumerSummary session(String bearer) {
        Context context = context();
        try {
            return identity.session(bearer, context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            if (exception.status() == 401 && "UNAUTHORIZED".equals(code)) {
                throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
            }
            log.warn("[内容身份] identity会话调用失败，status={}", exception.status());
            throw new BusinessException(503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE", "消费者认证服务暂不可用");
        }
    }

    private String bearer(boolean required) {
        var values = Collections.list(request.getHeaders("Authorization"));
        if (values.isEmpty() && !required) return null;
        if (values.size() != 1 || !values.getFirst().startsWith("Bearer ") || values.getFirst().length() <= 7) {
            throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
        }
        return values.getFirst();
    }

    private Context context() {
        String requestId = request.getHeader("X-Roamly-Request-Id");
        if (requestId == null || !requestId.matches("[A-Za-z0-9._:-]{1,128}")) requestId = UUID.randomUUID().toString();
        String trace = request.getHeader("traceparent");
        if (trace == null || !trace.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")) {
            trace = "00-" + UUID.randomUUID().toString().replace("-", "") + "-1234567890123456-01";
        }
        return new Context(requestId, trace);
    }

    private String reviewedCode(FeignException exception) {
        try { return json.readTree(exception.contentUTF8()).path("code").asString(); }
        catch (RuntimeException ignored) { return ""; }
    }

    private record Context(String requestId, String traceparent) {}
}
