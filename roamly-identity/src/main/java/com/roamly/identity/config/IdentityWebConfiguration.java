package com.roamly.identity.config;

import cn.dev33.satoken.interceptor.SaInterceptor;
import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.context.SaHolder;
import com.roamly.identity.service.AdminAuthService;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.*;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.*;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.*;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;

/** Preserves opaque consumer sessions and the monolith's documentation error contract. */
@Configuration
public class IdentityWebConfiguration implements WebMvcConfigurer {
    private final org.springframework.core.env.Environment environment;
    private final AdminAuthService adminAuthService;
    public IdentityWebConfiguration(org.springframework.core.env.Environment environment,
            AdminAuthService adminAuthService) {
        this.environment=environment; this.adminAuthService=adminAuthService;
    }
    @Bean public org.springdoc.core.customizers.OperationCustomizer stableRuntimeOperationIds() {
        // The monolith's enabled Knife4j extension publishes Controller_method, overriding annotation IDs.
        return (operation,handler)->handler.getBeanType() == com.roamly.identity.controller.AgentMemoryController.class
                || handler.getBeanType() == com.roamly.identity.controller.AgentHistoryController.class
                ? operation : operation.operationId(handler.getBeanType().getSimpleName()+"_"+handler.getMethod().getName());
    }
    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new SaInterceptor(handler->StpUtil.checkLogin())).addPathPatterns("/v1/**")
            .excludePathPatterns("/v1/auth/sms-codes","/v1/auth/sessions","/v1/auth/registrations","/v1/auth/password-sessions",
                "/v1/users/{userId}","/v1/users/{userId}/profile","/v1/admin/**");
        registry.addInterceptor(new SaInterceptor(handler -> adminAuthService.assertRequestAllowed(
                SaHolder.getRequest().getMethod(), SaHolder.getRequest().getRequestPath())))
            .addPathPatterns("/v1/admin/**")
            .excludePathPatterns("/v1/admin/auth/login");
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response,Object handler) {
                response.setStatus(404); return false;
            }
        }).addPathPatterns("/swagger-ui/**","/swagger-ui.html");
        if(environment.matchesProfiles("prod")) registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response,Object handler) {
                response.setStatus(404); return false;
            }
        }).addPathPatterns("/doc.html","/webjars/**","/v3/api-docs","/v3/api-docs/**");
    }
    @Override public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/doc.html").addResourceLocations("classpath:/META-INF/resources/");
        registry.addResourceHandler("/webjars/**").addResourceLocations("classpath:/META-INF/resources/webjars/");
    }
    @Bean public OpenAPI identityOpenApi() {
        return new OpenAPI().info(new Info().title("Roamly identity API").version("1.0.0"))
            .servers(List.of(new Server().url("/api")))
            .components(new Components().addSecuritySchemes("BearerAuth",new SecurityScheme()
                .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("opaque"))
                .addSecuritySchemes("ServiceIdentity",new SecurityScheme().type(SecurityScheme.Type.APIKEY)
                    .in(SecurityScheme.In.HEADER).name("X-Roamly-Service-Token")))
            .addSecurityItem(new SecurityRequirement().addList("BearerAuth"));
    }
    @Bean public OpenApiCustomizer errors() {
        return api -> {
            ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(com.roamly.identity.result.ErrorResult.class))
                .referencedSchemas.forEach(api.getComponents()::addSchemas);
            for (Class<?> model : List.of(com.roamly.identity.vo.PublicUserProfileVO.class, com.roamly.identity.dto.CityPreferenceUpdateDTO.class,
                    com.roamly.identity.dto.AvatarUpdateDTO.class,com.roamly.identity.vo.CurrentUserProfileVO.class))
                ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(model))
                    .referencedSchemas.forEach(api.getComponents()::addSchemas);
            api.getPaths().forEach((path,item)->item.readOperations().forEach(operation->{
                if(path.equals("/internal/v1/consumers/session") || path.equals("/internal/v1/admins/session"))
                    operation.setSecurity(List.of(new SecurityRequirement().addList("ServiceIdentity").addList("BearerAuth")));
                if(path.equals("/v1/users/{userId}") || path.equals("/v1/users/{userId}/profile")) operation.setSecurity(List.of());
                if(path.equals("/v1/users/{userId}/profile")) {
                    // Result的共享Schema名称不能表达不同泛型，此操作显式引用七字段公开资料。
                    Schema<?> result = new ObjectSchema().addProperty("code",new StringSchema().example("OK"))
                        .addProperty("message",new StringSchema()).addProperty("data",new Schema<>().$ref("#/components/schemas/PublicUserProfileVO"));
                    operation.getResponses().get("200").setContent(new Content().addMediaType("application/json",new MediaType().schema(result)));
                }
                if(path.equals("/v1/users/me/city-preference")) operation.getResponses().remove("200");
                if(path.equals("/v1/users/me/avatar")) {
                    Schema<?> result=new ObjectSchema().addProperty("code",new StringSchema()).addProperty("message",new StringSchema())
                        .addProperty("data",new Schema<>().$ref("#/components/schemas/CurrentUserProfileVO"));
                    operation.getResponses().get("200").setContent(new Content().addMediaType("application/json",new MediaType().schema(result)));
                }
                if(path.equals("/v1/admin/auth/login")) {
                    operation.setSecurity(List.of());
                } else if(path.startsWith("/v1/admin/")) {
                    ApiResponse forbidden = new ApiResponse().description("管理员无权执行此操作");
                    forbidden.setContent(new Content().addMediaType("application/json", new MediaType()
                        .schema(new Schema<>().$ref("#/components/schemas/ErrorResult"))));
                    operation.getResponses().putIfAbsent("403", forbidden);
                }
                if(path.startsWith("/v1/admin/users/{adminUserId}"))
                    operation.getResponses().putIfAbsent("404", new ApiResponse().description("管理员账号不存在")
                        .content(new Content().addMediaType("application/json", new MediaType()
                            .schema(new Schema<>().$ref("#/components/schemas/ErrorResult")))));
                if ((path.equals("/v1/admin/users") && "AdminUserController_create".equals(operation.getOperationId()))
                        || path.endsWith("/password-reset") || path.endsWith("/disablement")
                        || path.endsWith("/activation"))
                    operation.getResponses().remove("200");
                for(String status:List.of("400","409","429","500"))
                    operation.getResponses().putIfAbsent(status,new ApiResponse().description("请求或账号状态错误")
                        .content(new Content().addMediaType("application/json",new MediaType()
                            .schema(new Schema<>().$ref("#/components/schemas/ErrorResult")))));
                if(operation.getSecurity()!=null && !operation.getSecurity().isEmpty())
                    operation.getResponses().putIfAbsent("401",new ApiResponse().description("登录无效或已过期")
                        .content(new Content().addMediaType("application/json",new MediaType()
                            .schema(new Schema<>().$ref("#/components/schemas/ErrorResult")))));
            }));
        };
    }
}
