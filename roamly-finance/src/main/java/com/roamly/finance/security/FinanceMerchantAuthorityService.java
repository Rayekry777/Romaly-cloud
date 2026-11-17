package com.roamly.finance.security;

import com.roamly.finance.exception.FinanceBusinessException;

import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.clients.merchant.MerchantClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 每次商户资金查询都向merchant实时校验账号状态和门店归属。 */
@Service
public class FinanceMerchantAuthorityService {
    private static final Logger log = LoggerFactory.getLogger(
            FinanceMerchantAuthorityService.class);
    private final MerchantClient merchants;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public FinanceMerchantAuthorityService(MerchantClient merchants,
            HttpServletRequest request) {
        this.merchants = merchants;
        this.request = request;
    }

    /** 返回当前已激活商户权威摘要；依赖失败时不退化为本地身份。 */
    public MerchantAuthority current() {
        return currentContext().authority();
    }

    /** 在一次公开请求中固定权威商户、请求ID和追踪上下文供后续内部调用复用。 */
    public AuthorityContext currentContext() {
        String bearer = bearer();
        String requestId = requestId();
        String traceparent = traceparent();
        try {
            MerchantAuthority authority = merchants.session(bearer, requestId, traceparent);
            if (authority == null || !"ACTIVE".equals(authority.status())
                    || authority.shopId() == null) {
                throw new FinanceBusinessException(403, "MERCHANT_ACTIVATION_REQUIRED",
                        "商户账号尚未激活");
            }
            if (Long.parseLong(authority.id()) < 1 || Long.parseLong(authority.shopId()) < 1) {
                throw new NumberFormatException();
            }
            return new AuthorityContext(authority, requestId, traceparent);
        } catch (FinanceBusinessException exception) {
            throw exception;
        } catch (FeignException exception) {
            if (exception.status() == 401 && "UNAUTHORIZED".equals(downstreamCode(exception))) {
                throw FinanceBusinessException.unauthorized(
                        "UNAUTHORIZED", "登录已失效，请重新登录");
            }
            log.warn("[商户资金授权] merchant调用失败，status={}", exception.status());
            throw new FinanceBusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE",
                    "商户认证服务暂不可用");
        } catch (RuntimeException exception) {
            log.warn("[商户资金授权] merchant权威摘要无效");
            throw new FinanceBusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE",
                    "商户认证服务暂不可用");
        }
    }

    private String bearer() {
        var values = Collections.list(request.getHeaders("Authorization"));
        if (values.size() != 1 || !values.getFirst().startsWith("Bearer ")
                || values.getFirst().length() <= 7) {
            throw FinanceBusinessException.unauthorized(
                    "UNAUTHORIZED", "登录已失效，请重新登录");
        }
        return values.getFirst();
    }

    private String requestId() {
        String value = request.getHeader("X-Roamly-Request-Id");
        return value != null && value.matches("[A-Za-z0-9._:-]{1,128}")
                ? value : UUID.randomUUID().toString();
    }

    private String traceparent() {
        String value = request.getHeader("traceparent");
        return value != null && value.matches(
                "00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")
                ? value : "00-" + UUID.randomUUID().toString().replace("-", "")
                        + "-1234567890123456-01";
    }

    private String downstreamCode(FeignException exception) {
        try {
            return json.readTree(exception.contentUTF8()).path("code").asString();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    /** 一次请求内验证通过的商户权威摘要及内部链路上下文。 */
    public record AuthorityContext(MerchantAuthority authority, String requestId,
            String traceparent) {}
}
