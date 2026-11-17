package com.roamly.support.security;

import com.roamly.support.exception.SupportBusinessException;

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

/** 通过merchant权威会话解析当前已激活商户，不在support保存账号或门店事实。 */
@Service
public class SupportMerchantAuthority {
    private static final Logger log = LoggerFactory.getLogger(SupportMerchantAuthority.class);
    private final MerchantClient merchant;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public SupportMerchantAuthority(MerchantClient merchant, HttpServletRequest request) {
        this.merchant = merchant;
        this.request = request;
    }

    /** 要求唯一有效且已绑定门店的活动商户会话。 */
    public MerchantAuthority require() {
        String bearer = bearer();
        String requestId = requestId();
        String traceparent = traceparent();
        try {
            MerchantAuthority authority = merchant.session(bearer, requestId, traceparent);
            if (authority == null || !positive(authority.id())) {
                throw invalidAuthority();
            }
            if ("DISABLED".equals(authority.status())) {
                if ("SHOP_SUSPENSION".equals(authority.disabledSource())) {
                    throw new SupportBusinessException(
                            403, "MERCHANT_SHOP_SUSPENDED", "所属门店已停用");
                }
                throw new SupportBusinessException(
                        403, "MERCHANT_ACCOUNT_DISABLED", "商户账号已停用");
            }
            if (!"ACTIVE".equals(authority.status()) || authority.shopId() == null) {
                throw new SupportBusinessException(
                        403, "MERCHANT_ACTIVATION_REQUIRED", "商户账号尚未激活");
            }
            if (!positive(authority.shopId()) || authority.shopStatus() == null) {
                throw invalidAuthority();
            }
            if ("MISSING".equals(authority.shopStatus())) {
                throw SupportBusinessException.conflict(
                        "MERCHANT_SHOP_NOT_FOUND", "商户账号绑定的门店不存在");
            }
            if (!"ACTIVE".equals(authority.shopStatus())) {
                throw new SupportBusinessException(
                        403, "MERCHANT_SHOP_SUSPENDED", "所属门店当前不可经营");
            }
            return authority;
        } catch (SupportBusinessException exception) {
            throw exception;
        } catch (FeignException exception) {
            if (exception.status() == 401 && "UNAUTHORIZED".equals(reviewedCode(exception))) {
                throw SupportBusinessException.unauthorized(
                        "UNAUTHORIZED", "登录已失效，请重新登录");
            }
            log.warn("[客服商户身份] merchant会话调用失败，status={}", exception.status());
            throw new SupportBusinessException(
                    503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用");
        } catch (RuntimeException exception) {
            log.warn("[客服商户身份] merchant权威摘要无效");
            throw new SupportBusinessException(
                    503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用");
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

    private String reviewedCode(FeignException exception) {
        try {
            return json.readTree(exception.contentUTF8()).path("code").asString();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private boolean positive(String value) {
        return value != null && value.matches("[1-9][0-9]*")
                && Long.parseLong(value) > 0;
    }

    private SupportBusinessException invalidAuthority() {
        return new SupportBusinessException(
                503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用");
    }
}
