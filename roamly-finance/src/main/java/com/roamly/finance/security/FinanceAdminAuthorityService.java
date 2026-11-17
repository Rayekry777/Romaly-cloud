package com.roamly.finance.security;

import com.roamly.finance.exception.FinanceBusinessException;

import com.roamly.api.identity.AdminAuthority;
import com.roamly.clients.identity.IdentityClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 每个资金管理请求都向identity实时校验管理员会话和所需权限。 */
@Service
public class FinanceAdminAuthorityService {
    private static final String REFUND_PERMISSION = "REFUND_MANAGE";
    private static final Logger log = LoggerFactory.getLogger(
            FinanceAdminAuthorityService.class);
    private final IdentityClient identity;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public FinanceAdminAuthorityService(IdentityClient identity, HttpServletRequest request) {
        this.identity = identity;
        this.request = request;
    }

    /** 返回当前具备退款管理权限的有效管理员，认证依赖失败时关闭入口。 */
    public AdminAuthority current() {
        return current(REFUND_PERMISSION);
    }

    /** 参数绑定前只执行会话、账号和强制改密门禁，已确认的权限拒绝延至Service。 */
    public void businessAccess(HttpServletRequest servletRequest) {
        var values = Collections.list(servletRequest.getHeaders("Authorization"));
        if (values.size() != 1 || !values.getFirst().startsWith("Bearer ")
                || values.getFirst().length() <= 7) {
            throw FinanceBusinessException.unauthorized("UNAUTHORIZED", "登录已失效，请重新登录");
        }
        try {
            AdminAuthority authority = identity.adminSession(values.getFirst(), REFUND_PERMISSION,
                    requestId(servletRequest), traceparent(servletRequest));
            if (authority == null || authority.id() == null || authority.permissions() == null) {
                throw new FinanceBusinessException(503, "ADMIN_AUTH_SERVICE_UNAVAILABLE", "管理员认证服务暂不可用");
            }
            if (Long.parseLong(authority.id()) < 1) throw new NumberFormatException();
        } catch (FeignException exception) {
            String code = downstreamCode(exception);
            if (exception.status() == 403 && "ADMIN_FORBIDDEN".equals(code)) return;
            if (exception.status() == 401 && "UNAUTHORIZED".equals(code)) {
                throw FinanceBusinessException.unauthorized(code, "登录已失效，请重新登录");
            }
            if (exception.status() == 403 && "PASSWORD_CHANGE_REQUIRED".equals(code)) {
                throw new FinanceBusinessException(403, code, "请先修改初始或重置密码");
            }
            throw new FinanceBusinessException(503, "ADMIN_AUTH_SERVICE_UNAVAILABLE", "管理员认证服务暂不可用");
        } catch (FinanceBusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new FinanceBusinessException(503, "ADMIN_AUTH_SERVICE_UNAVAILABLE", "管理员认证服务暂不可用");
        }
    }

    /** 返回具备指定资金权限的有效管理员，不信任Gateway透传的角色或权限。 */
    public AdminAuthority current(String permission) {
        if (permission == null || !permission.matches("[A-Z_]{3,64}")) {
            throw new IllegalArgumentException("Invalid admin permission");
        }
        var values = Collections.list(request.getHeaders("Authorization"));
        if (values.size() != 1 || !values.getFirst().startsWith("Bearer ")
                || values.getFirst().length() <= 7) {
            throw FinanceBusinessException.unauthorized("UNAUTHORIZED", "登录已失效，请重新登录");
        }
        try {
            AdminAuthority authority = identity.adminSession(values.getFirst(), permission,
                    requestId(), traceparent());
            if (authority == null || authority.permissions() == null
                    || !authority.permissions().contains(permission)) {
                throw new FinanceBusinessException(
                        403, "ADMIN_FORBIDDEN", "当前管理员无权执行该操作");
            }
            return authority;
        } catch (FeignException exception) {
            String code = downstreamCode(exception);
            if (exception.status() == 401 && "UNAUTHORIZED".equals(code)) {
                throw FinanceBusinessException.unauthorized(code, "登录已失效，请重新登录");
            }
            if (exception.status() == 403 && "PASSWORD_CHANGE_REQUIRED".equals(code)) {
                throw new FinanceBusinessException(403, code, "请先修改初始或重置密码");
            }
            if (exception.status() == 403 && "ADMIN_FORBIDDEN".equals(code)) {
                throw new FinanceBusinessException(403, code, "当前管理员无权执行该操作");
            }
            log.warn("[资金管理授权] identity调用失败，permission={}，status={}",
                    permission, exception.status());
            throw new FinanceBusinessException(
                    503, "ADMIN_AUTH_SERVICE_UNAVAILABLE", "管理员认证服务暂不可用");
        }
    }

    public String requestId() {
        return requestId(request);
    }

    private String requestId(HttpServletRequest servletRequest) {
        String value = servletRequest.getHeader("X-Roamly-Request-Id");
        return value != null && value.matches("[A-Za-z0-9._:-]{1,128}")
                ? value : UUID.randomUUID().toString();
    }

    private String traceparent() {
        return traceparent(request);
    }

    private String traceparent(HttpServletRequest servletRequest) {
        String value = servletRequest.getHeader("traceparent");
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
}
