package com.roamly.support.security;

import com.roamly.support.exception.SupportBusinessException;

import com.roamly.api.identity.AdminAuthority;
import com.roamly.clients.identity.IdentityClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** 在进入support本地事务前向identity校验目标管理员当前状态和角色。 */
@Service
public class SupportTransferTargetAuthority {
    private static final Logger log = LoggerFactory.getLogger(
            SupportTransferTargetAuthority.class);
    private static final Set<String> ELIGIBLE_ROLES = Set.of(
            "CUSTOMER_SERVICE", "PLATFORM_ADMIN");
    private final IdentityClient identity;
    private final HttpServletRequest request;

    public SupportTransferTargetAuthority(
            IdentityClient identity, HttpServletRequest request) {
        this.identity = identity;
        this.request = request;
    }

    /** 返回启用的客服或平台管理员；不存在、停用或角色不符均保持单体400语义。 */
    public AdminAuthority requireEligible(long adminId) {
        try {
            AdminAuthority target = identity.adminAuthority(Long.toString(adminId),
                    requestId(), traceparent());
            if (target == null || !ELIGIBLE_ROLES.contains(target.role())) {
                throw invalidTarget();
            }
            return target;
        } catch (FeignException exception) {
            if (exception.status() == 400 || exception.status() == 401
                    || exception.status() == 404) {
                throw invalidTarget();
            }
            log.warn("[客服转交] identity目标管理员校验失败，status={}",
                    exception.status());
            throw new SupportBusinessException(503,
                    "ADMIN_AUTH_SERVICE_UNAVAILABLE", "管理员认证服务暂不可用");
        }
    }

    private SupportBusinessException invalidTarget() {
        return SupportBusinessException.badRequest(
                "INVALID_TRANSFER_TARGET", "目标账号不是启用的平台客服");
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
}
