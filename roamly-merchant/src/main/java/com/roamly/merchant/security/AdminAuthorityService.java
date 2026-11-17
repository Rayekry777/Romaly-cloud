package com.roamly.merchant.security;

import com.roamly.merchant.exception.BusinessException;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.clients.identity.IdentityClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 每次管理端请求都向identity校验当前会话与指定权限。 */
@Slf4j
@Service
public class AdminAuthorityService {
    public static final String ATTRIBUTE="roamly.admin.authority";
    private final IdentityClient identity;
    private final JsonMapper json=JsonMapper.builder().build();
    public AdminAuthorityService(IdentityClient identity) { this.identity=identity; }

    /** 使用外部Bearer和独立服务身份向identity校验指定管理员权限。 */
    public AdminAuthority authorize(HttpServletRequest request,String permission) {
        var values=Collections.list(request.getHeaders("Authorization"));
        if(values.size()!=1 || !values.getFirst().startsWith("Bearer ") || values.getFirst().length()<=7)
            throw new BusinessException(401,"UNAUTHORIZED","登录已失效，请重新登录");
        Context context=context(request);
        try {
            AdminAuthority authority=identity.adminSession(values.getFirst(),permission,context.requestId(),context.traceparent());
            request.setAttribute(ATTRIBUTE,authority);
            return authority;
        } catch(FeignException exception) {
            String code="";
            try { code=json.readTree(exception.contentUTF8()).path("code").asString(); }
            catch(RuntimeException ignored) { }
            if(exception.status()==401 && code.equals("UNAUTHORIZED"))
                throw new BusinessException(401,code,"登录已失效，请重新登录");
            if(exception.status()==403 && code.equals("PASSWORD_CHANGE_REQUIRED"))
                throw BusinessException.forbidden(code,"请先修改初始或重置密码");
            if(exception.status()==403 && code.equals("ADMIN_FORBIDDEN"))
                throw BusinessException.forbidden(code,"当前管理员无权执行该操作");
            log.warn("[入驻审核授权] identity调用失败，status={}",exception.status());
            throw new BusinessException(503,"ADMIN_AUTH_SERVICE_UNAVAILABLE","管理员认证服务暂不可用");
        }
    }

    /** 复用合法入口追踪上下文；缺失或非法时生成安全的内部上下文。 */
    public static Context context(HttpServletRequest request) {
        String requestId=request.getHeader("X-Roamly-Request-Id");
        if(requestId==null || !requestId.matches("[A-Za-z0-9._:-]{1,128}")) requestId=UUID.randomUUID().toString();
        String trace=request.getHeader("traceparent");
        if(trace==null || !trace.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]"))
            trace="00-"+UUID.randomUUID().toString().replace("-","")+"-1234567890123456-01";
        return new Context(requestId,trace);
    }

    public record Context(String requestId,String traceparent) {}
}
