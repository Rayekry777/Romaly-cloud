package com.roamly.product.security;

import com.roamly.product.exception.BusinessException;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.api.identity.AdminSummary;
import com.roamly.clients.identity.IdentityClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 每个商品管理请求都向identity实时校验管理员会话与券审核权限。 */
@Slf4j
@Service
public class ProductAdminAuthorityService {
    private static final String PERMISSION = "VOUCHER_REVIEW";
    private final IdentityClient identity;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public ProductAdminAuthorityService(IdentityClient identity, HttpServletRequest request) {
        this.identity = identity;
        this.request = request;
    }

    /** 返回当前具备券审核权限的有效管理员；认证依赖失败时关闭命令入口。 */
    public AdminAuthority current() {
        var values = Collections.list(request.getHeaders("Authorization"));
        if (values.size() != 1 || !values.getFirst().startsWith("Bearer ")
                || values.getFirst().length() <= 7) {
            throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
        }
        String requestId = requestId();
        String traceparent = traceparent();
        try {
            AdminAuthority authority = identity.adminSession(
                    values.getFirst(), PERMISSION, requestId, traceparent);
            if (authority == null || authority.permissions() == null
                    || !authority.permissions().contains(PERMISSION)) {
                throw new BusinessException(
                        403, "ADMIN_FORBIDDEN", "当前管理员无权执行该操作");
            }
            return authority;
        } catch (FeignException exception) {
            String code = downstreamCode(exception);
            if (exception.status() == 401 && "UNAUTHORIZED".equals(code)) {
                throw new BusinessException(401, code, "登录已失效，请重新登录");
            }
            if (exception.status() == 403 && "PASSWORD_CHANGE_REQUIRED".equals(code)) {
                throw new BusinessException(403, code, "请先修改初始或重置密码");
            }
            if (exception.status() == 403 && "ADMIN_FORBIDDEN".equals(code)) {
                throw new BusinessException(403, code, "当前管理员无权执行该操作");
            }
            log.warn("[商品审核授权] identity调用失败，status={}", exception.status());
            throw new BusinessException(503, "ADMIN_AUTH_SERVICE_UNAVAILABLE", "管理员认证服务暂不可用");
        }
    }

    /** 返回入口请求ID，供商品事务和审计事件共用。 */
    public String requestId() {
        String value = request.getHeader("X-Roamly-Request-Id");
        return value != null && value.matches("[A-Za-z0-9._:-]{1,128}")
                ? value : UUID.randomUUID().toString();
    }

    /** 读取已提交审核记录中的历史管理员显示名；账号已删除时与单体一样返回空。 */
    public String reviewerDisplayName(long reviewerId) {
        try {
            AdminSummary summary = identity.adminSummary(
                    Long.toString(reviewerId), requestId(), traceparent());
            return summary == null ? null : summary.displayName();
        } catch (FeignException exception) {
            String code = downstreamCode(exception);
            if (exception.status() == 404 && "ADMIN_NOT_FOUND".equals(code)) {
                return null;
            }
            log.warn("[商品审核] identity管理员摘要调用失败，status={}", exception.status());
            throw new BusinessException(
                    503, "ADMIN_SUMMARY_SERVICE_UNAVAILABLE", "管理员摘要服务暂不可用");
        }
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
