package com.roamly.product.security;

import com.roamly.product.exception.BusinessException;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.clients.merchant.MerchantClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 通过merchant权威会话执行商品管理认证，不读取merchant数据库或会话缓存。 */
@Slf4j
@Service
public class ProductMerchantAuthorityService {
    private final MerchantClient merchant;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public ProductMerchantAuthorityService(MerchantClient merchant, HttpServletRequest request) {
        this.merchant = merchant;
        this.request = request;
    }

    /** 返回当前有效商户会话；认证依赖失败时关闭商品管理入口。 */
    public MerchantAuthority current() {
        var authorizations = Collections.list(request.getHeaders("Authorization"));
        if (authorizations.size() != 1 || !authorizations.getFirst().startsWith("Bearer ")
                || authorizations.getFirst().length() <= 7) {
            throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
        }
        String requestId = requestId();
        String traceparent = request.getHeader("traceparent");
        if (traceparent == null || !traceparent.matches(
                "00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")) {
            traceparent = "00-" + UUID.randomUUID().toString().replace("-", "")
                    + "-1234567890123456-01";
        }
        try {
            return merchant.session(authorizations.getFirst(), requestId, traceparent);
        } catch (FeignException exception) {
            if (exception.status() == 401 && "UNAUTHORIZED".equals(downstreamCode(exception))) {
                throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
            }
            log.warn("[商品商户授权] merchant调用失败，status={}", exception.status());
            throw new BusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用");
        }
    }

    /** 返回当前受控请求ID，供本地事件与跨服务调用共用同一追踪标识。 */
    public String requestId() {
        String requestId = request.getHeader("X-Roamly-Request-Id");
        return requestId != null && requestId.matches("[A-Za-z0-9._:-]{1,128}")
                ? requestId : UUID.randomUUID().toString();
    }

    private String downstreamCode(FeignException exception) {
        try { return json.readTree(exception.contentUTF8()).path("code").asString(); }
        catch (RuntimeException ignored) { return ""; }
    }
}
