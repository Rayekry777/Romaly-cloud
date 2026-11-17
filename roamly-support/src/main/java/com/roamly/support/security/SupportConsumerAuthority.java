package com.roamly.support.security;

import com.roamly.support.exception.SupportBusinessException;

import com.roamly.api.identity.ConsumerSummary;
import com.roamly.clients.identity.ConsumerIdentityClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 通过identity权威接口解析当前消费者，不在support保存会话事实。 */
@Service
public class SupportConsumerAuthority {
    private static final Logger log = LoggerFactory.getLogger(SupportConsumerAuthority.class);
    private final ConsumerIdentityClient identity;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public SupportConsumerAuthority(ConsumerIdentityClient identity,
            HttpServletRequest request) {
        this.identity = identity;
        this.request = request;
    }

    /** 要求唯一且有效的消费者Bearer会话。 */
    public ConsumerSummary require() {
        String bearer = bearer();
        Context context = context();
        try {
            return identity.session(bearer, context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            if (exception.status() == 401 && "UNAUTHORIZED".equals(reviewedCode(exception))) {
                throw SupportBusinessException.unauthorized(
                        "UNAUTHORIZED", "登录已失效，请重新登录");
            }
            log.warn("[客服身份] identity会话调用失败，status={}", exception.status());
            throw new SupportBusinessException(
                    503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE", "消费者认证服务暂不可用");
        }
    }

    private String bearer() {
        var values = Collections.list(request.getHeaders("Authorization"));
        if (values.size() != 1 || !values.getFirst().startsWith("Bearer ")
                || values.getFirst().length() <= 7) {
            throw SupportBusinessException.unauthorized(
                    "UNAUTHORIZED", "登录已失效，请重新登录");
        }
        return values.getFirst();
    }

    private Context context() {
        String requestId = request.getHeader("X-Roamly-Request-Id");
        if (requestId == null || !requestId.matches("[A-Za-z0-9._:-]{1,128}")) {
            requestId = UUID.randomUUID().toString();
        }
        String trace = request.getHeader("traceparent");
        if (trace == null || !trace.matches(
                "00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")) {
            trace = "00-" + UUID.randomUUID().toString().replace("-", "")
                    + "-1234567890123456-01";
        }
        return new Context(requestId, trace);
    }

    private String reviewedCode(FeignException exception) {
        try {
            return json.readTree(exception.contentUTF8()).path("code").asString();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private record Context(String requestId, String traceparent) {}
}
