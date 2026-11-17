package com.roamly.finance.security;

import com.roamly.finance.exception.FinanceBusinessException;

import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.clients.merchant.MerchantAfterSalesClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 实时校验商户售后经营门禁和读、创建权限。 */
@Service
public class FinanceMerchantAfterSalesAuthority {
    private static final Logger log = LoggerFactory.getLogger(FinanceMerchantAfterSalesAuthority.class);
    private static final String CONTEXT = FinanceMerchantAfterSalesAuthority.class.getName() + ".context";
    private final MerchantAfterSalesClient merchants;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public FinanceMerchantAfterSalesAuthority(MerchantAfterSalesClient merchants,
            HttpServletRequest request) {
        this.merchants = merchants;
        this.request = request;
    }

    /** 在MVC参数绑定前使用过滤器持有的原始请求执行商户会话与经营门禁。 */
    public MerchantAuthority businessAccess(HttpServletRequest servletRequest) {
        return invoke(Mode.ACCESS, servletRequest);
    }
    /** 参数绑定后校验AFTER_SALES_READ。 */
    public MerchantAuthority reader() { return invoke(Mode.READER, request); }
    /** candidate参数绑定后校验AFTER_SALES_CREATE。 */
    public MerchantAuthority creator() { return invoke(Mode.CREATOR, request); }
    /** 返回当前请求的稳定请求ID。 */
    public String requestId() { return context(request).requestId(); }
    /** 返回当前请求的标准追踪上下文。 */
    public String traceparent() { return context(request).traceparent(); }

    private MerchantAuthority invoke(Mode mode, HttpServletRequest servletRequest) {
        Context context = context(servletRequest);
        try {
            MerchantAuthority authority = switch (mode) {
                case ACCESS -> merchants.access(bearer(servletRequest), context.requestId(), context.traceparent());
                case READER -> merchants.reader(bearer(servletRequest), context.requestId(), context.traceparent());
                case CREATOR -> merchants.creator(bearer(servletRequest), context.requestId(), context.traceparent());
            };
            validate(authority);
            return authority;
        } catch (FinanceBusinessException exception) {
            throw exception;
        } catch (FeignException exception) {
            throw translate(exception);
        } catch (RuntimeException exception) {
            log.warn("[商户售后授权] merchant权威摘要无效，mode={}", mode);
            throw unavailable();
        }
    }

    private void validate(MerchantAuthority authority) {
        if (authority == null || !"ACTIVE".equals(authority.status()) || authority.shopId() == null
                || parse(authority.id()) < 1 || parse(authority.shopId()) < 1) throw unavailable();
    }

    private FinanceBusinessException translate(FeignException exception) {
        String code = downstreamCode(exception);
        Set<String> allowed = Set.of("UNAUTHORIZED", "MERCHANT_ACCOUNT_DISABLED",
                "MERCHANT_SHOP_SUSPENDED", "MERCHANT_ACTIVATION_REQUIRED",
                "MERCHANT_FORBIDDEN", "MERCHANT_SHOP_NOT_FOUND");
        if (allowed.contains(code) && Set.of(401, 403, 409).contains(exception.status())) {
            return new FinanceBusinessException(exception.status(), code, message(code));
        }
        log.warn("[商户售后授权] merchant调用失败，status={}", exception.status());
        return unavailable();
    }

    private String message(String code) {
        return switch (code) {
            case "UNAUTHORIZED" -> "登录已失效，请重新登录";
            case "MERCHANT_ACCOUNT_DISABLED" -> "商户账号已停用";
            case "MERCHANT_SHOP_SUSPENDED" -> "所属门店当前不可经营";
            case "MERCHANT_ACTIVATION_REQUIRED" -> "商户账号尚未激活";
            case "MERCHANT_FORBIDDEN" -> "当前角色无权执行该操作";
            case "MERCHANT_SHOP_NOT_FOUND" -> "商户账号绑定的门店不存在";
            default -> "商户认证服务暂不可用";
        };
    }

    private String downstreamCode(FeignException exception) {
        try { return json.readTree(exception.contentUTF8()).path("code").asString(); }
        catch (RuntimeException ignored) { return ""; }
    }

    private String bearer(HttpServletRequest servletRequest) {
        var values = Collections.list(servletRequest.getHeaders("Authorization"));
        if (values.size() != 1 || !values.getFirst().startsWith("Bearer ")
                || values.getFirst().length() <= 7) {
            throw FinanceBusinessException.unauthorized("UNAUTHORIZED", "登录已失效，请重新登录");
        }
        return values.getFirst();
    }

    private Context context(HttpServletRequest servletRequest) {
        Object existing = servletRequest.getAttribute(CONTEXT);
        if (existing instanceof Context value) return value;
        String requestId = servletRequest.getHeader("X-Roamly-Request-Id");
        if (requestId == null || !requestId.matches("[A-Za-z0-9._:-]{1,128}")) requestId = UUID.randomUUID().toString();
        String trace = servletRequest.getHeader("traceparent");
        if (trace == null || !trace.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")) {
            trace = "00-" + UUID.randomUUID().toString().replace("-", "") + "-1234567890123456-01";
        }
        Context value = new Context(requestId, trace);
        servletRequest.setAttribute(CONTEXT, value);
        return value;
    }

    private long parse(String value) { return Long.parseLong(value); }
    private FinanceBusinessException unavailable() {
        return new FinanceBusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用");
    }
    private enum Mode { ACCESS, READER, CREATOR }
    private record Context(String requestId, String traceparent) {}
}
