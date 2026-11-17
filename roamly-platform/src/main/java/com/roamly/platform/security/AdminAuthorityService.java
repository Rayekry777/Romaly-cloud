package com.roamly.platform.security;

import com.roamly.platform.exception.BusinessException;

import com.roamly.api.identity.AdminAuthority;
import com.roamly.clients.identity.IdentityClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 通过独立签名从identity获取当前授权，不读取外域数据库或会话缓存。 */
@Slf4j
@Service
public class AdminAuthorityService {
    public static final String ATTRIBUTE = "roamly.admin.authority";
    private final IdentityClient identity;
    private final JsonMapper json = JsonMapper.builder().build();
    public AdminAuthorityService(IdentityClient identity) { this.identity = identity; }

    /** 会话检查先于MVC参数校验；固定角色都持有DASHBOARD_READ，审计权限由业务层再判定。 */
    public AdminAuthority current(HttpServletRequest request) {
        var headers = Collections.list(request.getHeaders("Authorization"));
        if (headers.size() != 1 || !headers.getFirst().startsWith("Bearer ") || headers.getFirst().length() <= 7)
            throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
        String id = request.getHeader("X-Roamly-Request-Id");
        if (id == null || !id.matches("[A-Za-z0-9._:-]{1,128}")) id = UUID.randomUUID().toString();
        String trace = request.getHeader("traceparent");
        if (trace == null || !trace.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]"))
            trace = "00-" + UUID.randomUUID().toString().replace("-", "") + "-1234567890123456-01";
        try {
            return identity.adminSession(headers.getFirst(), "DASHBOARD_READ", id, trace);
        } catch (FeignException exception) {
            // Never propagate Feign's request-bearing exception or trust arbitrary downstream error bodies.
            String code = "";
            try { code = json.readTree(exception.contentUTF8()).path("code").asString(); }
            catch (RuntimeException ignored) { }
            if (exception.status() == 401 && code.equals("UNAUTHORIZED"))
                throw new BusinessException(401, code, "登录已失效，请重新登录");
            if (exception.status() == 403 && code.equals("PASSWORD_CHANGE_REQUIRED"))
                throw new BusinessException(403, code, "请先修改初始或重置密码");
            if (exception.status() == 403 && code.equals("ADMIN_FORBIDDEN"))
                throw BusinessException.forbidden(code, "当前管理员无权执行该操作");
            log.warn("[审计授权] identity调用失败，status={}", exception.status());
            throw new BusinessException(503, "ADMIN_AUTH_SERVICE_UNAVAILABLE", "管理员认证服务暂不可用");
        }
    }

    /** 一次性票据消费后按ID重新确认管理员当前账号状态与权限。 */
    public AdminAuthority currentById(String adminId, HttpServletRequest request) {
        String id = request.getHeader("X-Roamly-Request-Id");
        if (id == null || !id.matches("[A-Za-z0-9._:-]{1,128}")) id = UUID.randomUUID().toString();
        String trace = request.getHeader("traceparent");
        if (trace == null || !trace.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]"))
            trace = "00-" + UUID.randomUUID().toString().replace("-", "") + "-1234567890123456-01";
        try {
            return identity.adminAuthority(adminId, id, trace);
        } catch (FeignException exception) {
            String code = "";
            try { code = json.readTree(exception.contentUTF8()).path("code").asString(); }
            catch (RuntimeException ignored) { }
            if (exception.status() == 401 && code.equals("UNAUTHORIZED"))
                throw new BusinessException(401, code, "登录已失效，请重新登录");
            log.warn("[实时连接授权] identity调用失败，status={}", exception.status());
            throw new BusinessException(503, "ADMIN_AUTH_SERVICE_UNAVAILABLE", "管理员认证服务暂不可用");
        }
    }
}
