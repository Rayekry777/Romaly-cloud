package com.roamly.merchant.config;

import com.roamly.merchant.security.AdminAuthorityService;

import cn.dev33.satoken.context.SaHolder;
import cn.dev33.satoken.interceptor.SaInterceptor;
import com.roamly.merchant.result.ErrorResult;
import com.roamly.merchant.service.MerchantAuthService;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Keeps runtime operation IDs and documentation behavior aligned with the monolith. */
@Configuration
public class MerchantWebConfiguration implements WebMvcConfigurer {
    private final Environment environment;
    private final MerchantAuthService merchantAuthService;
    private final ObjectProvider<AdminAuthorityService> adminAuthorityService;

    public MerchantWebConfiguration(Environment environment, MerchantAuthService merchantAuthService,
            ObjectProvider<AdminAuthorityService> adminAuthorityService) {
        this.environment = environment;
        this.merchantAuthService = merchantAuthService;
        this.adminAuthorityService = adminAuthorityService;
    }

    @Bean
    public org.springdoc.core.customizers.OperationCustomizer stableRuntimeOperationIds() {
        return (operation, handler) -> operation.operationId(
                handler.getBeanType().getSimpleName() + "_" + handler.getMethod().getName());
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new SaInterceptor(handler -> merchantAuthService.assertRequestAllowed(
                        SaHolder.getRequest().getMethod(), SaHolder.getRequest().getRequestPath())))
                .addPathPatterns("/v1/merchant/**")
                .excludePathPatterns(
                        "/v1/merchant/auth/sms-codes",
                        "/v1/merchant/auth/login",
                        "/v1/merchant/auth/registrations",
                        "/v1/merchant/auth/password-sessions");
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response,Object handler) {
                adminAuthorityService.getObject().authorize(request,"MERCHANT_APPLICATION_REVIEW");
                return true;
            }
        }).addPathPatterns("/v1/admin/merchant-applications", "/v1/admin/merchant-applications/**");
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response,Object handler) {
                adminAuthorityService.getObject().authorize(request,"SHOP_GOVERN");
                return true;
            }
        }).addPathPatterns("/v1/admin/shops", "/v1/admin/shops/**");
        registry.addInterceptor(notFoundInterceptor()).addPathPatterns("/swagger-ui/**", "/swagger-ui.html");
        if (environment.matchesProfiles("prod")) {
            registry.addInterceptor(notFoundInterceptor())
                    .addPathPatterns("/doc.html", "/webjars/**", "/v3/api-docs", "/v3/api-docs/**");
        }
    }

    private static HandlerInterceptor notFoundInterceptor() {
        return new HandlerInterceptor() {
            @Override
            public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response, Object handler) {
                response.setStatus(404);
                return false;
            }
        };
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/doc.html").addResourceLocations("classpath:/META-INF/resources/");
        registry.addResourceHandler("/webjars/**").addResourceLocations("classpath:/META-INF/resources/webjars/");
    }

    @Bean
    public OpenAPI merchantOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Roamly merchant API").version("1.0.0"))
                .servers(List.of(new Server().url("/api")))
                .components(new Components().addSecuritySchemes("BearerAuth", new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("opaque"))
                        .addSecuritySchemes("ServiceIdentity", new SecurityScheme().type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.HEADER).name("X-Roamly-Service-Token")))
                .addSecurityItem(new SecurityRequirement().addList("BearerAuth"));
    }

    @Bean
    public OpenApiCustomizer errors() {
        return api -> {
            ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(ErrorResult.class))
                    .referencedSchemas.forEach(api.getComponents()::addSchemas);
            ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(com.roamly.merchant.vo.ShopVO.class))
                    .referencedSchemas.forEach(api.getComponents()::addSchemas);
            api.getPaths().forEach((path, item) -> item.readOperations().forEach(operation -> {
                if (path.equals("/internal/v1/merchants/session") || path.equals("/internal/v1/merchants/order-reader")
                        || path.equals("/internal/v1/merchants/redemption-reader")) {
                    operation.setSecurity(List.of(new SecurityRequirement()
                            .addList("ServiceIdentity").addList("BearerAuth")));
                }
                if (path.equals("/v1/shops") || path.equals("/v1/shops/{shopId}")
                        || path.equals("/v1/cities") || path.startsWith("/v1/shop-types")
                        || path.equals("/v1/location/context")
                        || path.equals("/v1/merchant/auth/sms-codes")
                        || path.equals("/v1/merchant/auth/login")
                        || path.equals("/v1/merchant/auth/registrations")
                        || path.equals("/v1/merchant/auth/password-sessions")) {
                    operation.setSecurity(List.of());
                }
                for (String status : List.of("400", "500")) {
                    operation.getResponses().putIfAbsent(status, new ApiResponse()
                            .description("请求参数或服务错误")
                            .content(new Content().addMediaType("application/json", new MediaType()
                                    .schema(new Schema<>().$ref("#/components/schemas/ErrorResult")))));
                }
                if (path.equals("/v1/shops") || path.equals("/v1/shops/{shopId}")) {
                    operation.getResponses().putIfAbsent("404", new ApiResponse().description("城市未开放或商户不存在、已停用")
                            .content(new Content().addMediaType("application/json", new MediaType()
                                    .schema(new Schema<>().$ref("#/components/schemas/ErrorResult")))));
                    operation.getResponses().putIfAbsent("503", new ApiResponse().description("商品权威查询暂不可用")
                            .content(new Content().addMediaType("application/json", new MediaType()
                                    .schema(new Schema<>().$ref("#/components/schemas/ErrorResult")))));
                }
                if (operation.getSecurity() != null && !operation.getSecurity().isEmpty()) {
                    operation.getResponses().putIfAbsent("401", new ApiResponse()
                            .description(path.startsWith("/v1/admin/") ? "管理员登录无效或已过期":"商户登录无效或已过期")
                            .content(new Content().addMediaType("application/json", new MediaType()
                                    .schema(new Schema<>().$ref("#/components/schemas/ErrorResult")))));
                }
                if (path.startsWith("/v1/merchant/application")) {
                    operation.getResponses().putIfAbsent("403", new ApiResponse()
                            .description("当前商户角色无权维护入驻申请")
                            .content(new Content().addMediaType("application/json", new MediaType()
                                    .schema(new Schema<>().$ref("#/components/schemas/ErrorResult")))));
                }
                if (path.startsWith("/v1/admin/merchant-applications")) {
                    operation.getResponses().putIfAbsent("403", new ApiResponse()
                            .description("当前管理员无审核权限")
                            .content(new Content().addMediaType("application/json", new MediaType()
                                    .schema(new Schema<>().$ref("#/components/schemas/ErrorResult")))));
                    operation.getResponses().putIfAbsent("503", new ApiResponse()
                            .description("管理员认证、媒体、摘要或审计服务不可用")
                            .content(new Content().addMediaType("application/json", new MediaType()
                                    .schema(new Schema<>().$ref("#/components/schemas/ErrorResult")))));
                }
                if (path.startsWith("/v1/admin/shops")) {
                    operation.getResponses().putIfAbsent("403", new ApiResponse()
                            .description("当前管理员无门店治理权限")
                            .content(new Content().addMediaType("application/json", new MediaType()
                                    .schema(new Schema<>().$ref("#/components/schemas/ErrorResult")))));
                    operation.getResponses().putIfAbsent("503", new ApiResponse()
                            .description("管理员认证、摘要、审计或会话服务不可用")
                            .content(new Content().addMediaType("application/json", new MediaType()
                                    .schema(new Schema<>().$ref("#/components/schemas/ErrorResult")))));
                }
            }));
        };
    }
}
