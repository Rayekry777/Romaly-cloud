package com.roamly.platform.config;

import com.roamly.platform.controller.internal.InternalUserAvatarController;
import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.security.InternalUserAvatarFilter;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;

/** 在正文绑定前复核签名路径，编码别名不能跳过Filter后触达媒体命令。 */
@Configuration
public class UserAvatarWebConfiguration implements WebMvcConfigurer {
    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response,Object handler) {
                if(!(handler instanceof HandlerMethod method)||method.getBeanType()!=InternalUserAvatarController.class) return true;
                String path=switch(method.getMethod().getName()) {
                    case "prepare" -> InternalUserAvatarFilter.PREPARE;
                    case "commit" -> InternalUserAvatarFilter.COMMIT;
                    case "rollback" -> InternalUserAvatarFilter.ROLLBACK;
                    case "snapshot" -> InternalUserAvatarFilter.SNAPSHOT;
                    default -> throw new IllegalStateException("Unknown avatar handler");
                };
                if(!path.equals(request.getAttribute(InternalUserAvatarFilter.VERIFIED)))
                    throw new BusinessException(401,"INVALID_SERVICE_IDENTITY","内部服务请求未通过验证");
                return true;
            }
        });
    }
}
