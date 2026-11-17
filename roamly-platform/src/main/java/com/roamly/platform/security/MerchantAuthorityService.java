package com.roamly.platform.security;

import com.roamly.platform.exception.BusinessException;

import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.clients.merchant.MerchantClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 通过签名内部调用获取当前商户权威状态，不读取merchant数据库或Redis。 */
@Slf4j
@Service
public class MerchantAuthorityService {
    public static final String ATTRIBUTE = "roamly.merchant.authority";
    private final MerchantClient merchant;
    private final JsonMapper json = JsonMapper.builder().build();

    public MerchantAuthorityService(MerchantClient merchant) {
        this.merchant = merchant;
    }

    /** 绑定入口Bearer、请求ID和追踪上下文，失败时禁止媒体操作。 */
    public MerchantAuthority current(HttpServletRequest request) {
        return current(Collections.list(request.getHeaders("Authorization")),
            request.getHeader("X-Roamly-Request-Id"), request.getHeader("traceparent"));
    }

    /** WebSocket握手与HTTP入口共用同一权威商户会话校验。 */
    MerchantAuthority current(List<String> headers, String requestId, String trace) {
        if (headers.size() != 1 || !headers.getFirst().startsWith("Bearer ") || headers.getFirst().length() <= 7) {
            throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
        }
        if (requestId == null || !requestId.matches("[A-Za-z0-9._:-]{1,128}")) {
            requestId = UUID.randomUUID().toString();
        }
        if (trace == null || !trace.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")) {
            trace = "00-" + UUID.randomUUID().toString().replace("-", "") + "-1234567890123456-01";
        }
        try {
            return merchant.session(headers.getFirst(), requestId, trace);
        } catch (FeignException exception) {
            String code = "";
            try {
                code = json.readTree(exception.contentUTF8()).path("code").asString();
            } catch (RuntimeException ignored) {
                // Only a reviewed downstream code may be propagated.
            }
            if (exception.status() == 401 && code.equals("UNAUTHORIZED")) {
                throw new BusinessException(401, code, "登录已失效，请重新登录");
            }
            log.warn("[商户授权] merchant调用失败，status={}", exception.status());
            throw new BusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用");
        }
    }
}
