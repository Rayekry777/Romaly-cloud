package com.roamly.support.security;

import com.roamly.support.exception.SupportBusinessException;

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

/** 每个客服管理请求都向identity实时确认会话与所需权限。 */
@Service
public class SupportAdminAuthority {
    static final String READ_PERMISSION = "CUSTOMER_SERVICE_READ";
    static final String MANAGE_PERMISSION = "CUSTOMER_SERVICE_MANAGE";
    private static final Logger log = LoggerFactory.getLogger(SupportAdminAuthority.class);
    private final IdentityClient identity;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public SupportAdminAuthority(IdentityClient identity, HttpServletRequest request) {
        this.identity = identity;
        this.request = request;
    }

    /** 返回具备客服读取权限的有效管理员；identity异常时失败关闭。 */
    public AdminAuthority requireRead() {
        return require(READ_PERMISSION);
    }

    /** 返回具备客服治理权限的有效管理员；不以只读权限替代写授权。 */
    public AdminAuthority requireManage() {
        return require(MANAGE_PERMISSION);
    }

    private AdminAuthority require(String permission) {
        var values = Collections.list(request.getHeaders("Authorization"));
        if (values.size() != 1 || !values.getFirst().startsWith("Bearer ")
                || values.getFirst().length() <= 7) {
            throw SupportBusinessException.unauthorized(
                    "UNAUTHORIZED", "登录已失效，请重新登录");
        }
        String requestId = requestId();
        String traceparent = traceparent();
        try {
            AdminAuthority authority = identity.adminSession(values.getFirst(),
                    permission, requestId, traceparent);
            if (authority == null || authority.permissions() == null
                    || !authority.permissions().contains(permission)) {
                throw new SupportBusinessException(
                        403, "ADMIN_FORBIDDEN", "当前管理员无权执行该操作");
            }
            return authority;
        } catch (FeignException exception) {
            String code = downstreamCode(exception);
            if (exception.status() == 401 && "UNAUTHORIZED".equals(code)) {
                throw SupportBusinessException.unauthorized(
                        code, "登录已失效，请重新登录");
            }
            if (exception.status() == 403 && "PASSWORD_CHANGE_REQUIRED".equals(code)) {
                throw new SupportBusinessException(
                        403, code, "请先修改初始或重置密码");
            }
            if (exception.status() == 403 && "ADMIN_FORBIDDEN".equals(code)) {
                throw new SupportBusinessException(
                        403, code, "当前管理员无权执行该操作");
            }
            log.warn("[客服管理授权] identity调用失败，status={}", exception.status());
            throw new SupportBusinessException(503,
                    "ADMIN_AUTH_SERVICE_UNAVAILABLE", "管理员认证服务暂不可用");
        }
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
}
