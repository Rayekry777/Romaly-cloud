package com.roamly.platform.security;

import com.roamly.platform.exception.BusinessException;

import com.roamly.api.identity.ConsumerSummary;
import com.roamly.clients.identity.ConsumerIdentityClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 使用独立最小权限服务身份校验消费者会话。 */
@Slf4j
@Service
public class ConsumerAuthorityService {
    public static final String ATTRIBUTE = "roamly.consumer.authority";
    private final ConsumerIdentityClient identity;
    private final JsonMapper json = JsonMapper.builder().build();

    public ConsumerAuthorityService(ConsumerIdentityClient identity) {
        this.identity = identity;
    }

    /** 将外部Bearer只交给identity权威校验，platform不解析或缓存会话。 */
    public ConsumerSummary current(HttpServletRequest request) {
        var headers = Collections.list(request.getHeaders("Authorization"));
        if (headers.size() != 1 || !headers.getFirst().startsWith("Bearer ") || headers.getFirst().length() <= 7) {
            throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
        }
        String requestId = request.getHeader("X-Roamly-Request-Id");
        if (requestId == null || !requestId.matches("[A-Za-z0-9._:-]{1,128}")) {
            requestId = UUID.randomUUID().toString();
        }
        String trace = request.getHeader("traceparent");
        if (trace == null || !trace.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")) {
            trace = "00-" + UUID.randomUUID().toString().replace("-", "") + "-1234567890123456-01";
        }
        try {
            return identity.session(headers.getFirst(), requestId, trace);
        } catch (FeignException exception) {
            String code = "";
            try {
                code = json.readTree(exception.contentUTF8()).path("code").asString();
            } catch (RuntimeException ignored) {
                // Only a reviewed downstream code may cross the boundary.
            }
            if (exception.status() == 401 && code.equals("UNAUTHORIZED")) {
                throw new BusinessException(401, code, "登录已失效，请重新登录");
            }
            log.warn("[消费者媒体授权] identity调用失败，status={}", exception.status());
            throw new BusinessException(503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE", "消费者认证服务暂不可用");
        }
    }
}
