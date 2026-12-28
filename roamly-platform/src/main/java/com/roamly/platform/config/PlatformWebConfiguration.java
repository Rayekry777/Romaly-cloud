package com.roamly.platform.config;

import com.roamly.platform.realtime.AdminEventTicketView;
import com.roamly.platform.result.ErrorResult;
import com.roamly.platform.security.AdminAuthorityService;
import com.roamly.platform.security.ConsumerAuthorityService;
import com.roamly.platform.security.MerchantAuthorityService;
import com.roamly.platform.vo.AdminAuditLogVO;
import com.roamly.platform.vo.BusinessMediaView;
import com.roamly.platform.vo.ConsumerMediaView;

import com.roamly.api.platform.SupportMediaContentSnapshot;
import com.roamly.api.platform.SupportMediaDeleteReceipt;
import com.roamly.api.platform.SupportMediaObjectCommand;
import com.roamly.api.platform.SupportMediaObjectSnapshot;
import com.roamly.api.platform.SupportMediaUploadCommand;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.*;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.*;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.*;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;

/** 公开入口验证权威身份，内部命令仅接受各自签名范围。 */
@Configuration
public class PlatformWebConfiguration implements WebMvcConfigurer {
    private final ObjectProvider<AdminAuthorityService> authority;
    private final ObjectProvider<MerchantAuthorityService> merchantAuthority;
    private final ObjectProvider<ConsumerAuthorityService> consumerAuthority;
    private final Environment environment;
    public PlatformWebConfiguration(ObjectProvider<AdminAuthorityService> authority,
            ObjectProvider<MerchantAuthorityService> merchantAuthority,
            ObjectProvider<ConsumerAuthorityService> consumerAuthority, Environment environment) {
        this.authority = authority; this.merchantAuthority = merchantAuthority;
        this.consumerAuthority = consumerAuthority; this.environment = environment;
    }
    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response, Object handler) {
                // Feign's codecs depend on MVC configuration; resolve the service only after startup.
                request.setAttribute(AdminAuthorityService.ATTRIBUTE, authority.getObject().current(request));
                return true;
            }
        }).addPathPatterns("/v1/admin/audit-logs", "/v1/admin/event-tickets", "/v1/admin/ai/**", "/v1/admin/storage/**");
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response, Object handler) {
                request.setAttribute(MerchantAuthorityService.ATTRIBUTE, merchantAuthority.getObject().current(request));
                return true;
            }
        }).addPathPatterns("/v1/merchant/business-media/**");
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response, Object handler) {
                request.setAttribute(ConsumerAuthorityService.ATTRIBUTE, consumerAuthority.getObject().current(request));
                return true;
            }
        }).addPathPatterns("/v1/media/images/**", "/v1/media/images");
        HandlerInterceptor blocked = new HandlerInterceptor() {
            @Override public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response, Object handler) {
                response.setStatus(404); return false;
            }
        };
        registry.addInterceptor(blocked).addPathPatterns("/swagger-ui.html", "/swagger-ui/**");
        if (environment.matchesProfiles("prod")) registry.addInterceptor(blocked)
            .addPathPatterns("/doc.html", "/webjars/**", "/v3/api-docs", "/v3/api-docs/**");
    }
    @Override public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/doc.html").addResourceLocations("classpath:/META-INF/resources/");
        registry.addResourceHandler("/webjars/**").addResourceLocations("classpath:/META-INF/resources/webjars/");
    }
    @Bean public OpenAPI platformOpenApi() {
        return new OpenAPI().info(new Info().title("Roamly platform API").version("1.0.0"))
            .servers(List.of(new Server().url("/api"))).components(new Components().addSecuritySchemes("BearerAuth",
                new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("opaque"))
                .addSecuritySchemes("ServiceIdentity",new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER).name("X-Roamly-Service-Token")));
    }
    @Bean public OpenApiCustomizer errors() {
        return api -> {
            ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(ErrorResult.class))
                .referencedSchemas.forEach(api.getComponents()::addSchemas);
            ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(AdminAuditLogVO.class))
                .referencedSchemas.forEach(api.getComponents()::addSchemas);
            ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(BusinessMediaView.class))
                .referencedSchemas.forEach(api.getComponents()::addSchemas);
            ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(ConsumerMediaView.class))
                .referencedSchemas.forEach(api.getComponents()::addSchemas);
            ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(AdminEventTicketView.class))
                .referencedSchemas.forEach(api.getComponents()::addSchemas);
            for (Class<?> type : List.of(SupportMediaUploadCommand.class,
                    SupportMediaObjectCommand.class, SupportMediaObjectSnapshot.class,
                    SupportMediaContentSnapshot.class, SupportMediaDeleteReceipt.class)) {
                ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(type))
                    .referencedSchemas.forEach(api.getComponents()::addSchemas);
            }
            api.getPaths().values().forEach(item -> item.readOperations().forEach(op -> {
                boolean internalAudit=op.getOperationId().equals("InternalAuditController_append");
                boolean internalMedia=op.getOperationId().startsWith("InternalMediaController_")
                        || Set.of("prepareUserAvatarMedia","commitUserAvatarMedia","rollbackUserAvatarMedia","getUserAvatarMediaSnapshot").contains(op.getOperationId())
                        || Set.of("uploadSupportMediaObject", "readSupportMediaObject",
                                "deleteSupportMediaObject").contains(op.getOperationId());
                boolean media=op.getOperationId().startsWith("BusinessMediaController_");
                boolean consumerMedia=op.getOperationId().startsWith("MediaAssetController_");
                boolean issueEventTicket=op.getOperationId().equals("RealtimeEventController_ticket");
                boolean subscribeAdminEvents=op.getOperationId().equals("RealtimeEventController_events");
                if (subscribeAdminEvents) op.setSecurity(List.of());
                List<String> codes = internalAudit
                        ? List.of("400","401","403","409","413","415","500","503")
                        : internalMedia ? List.of("400","401","403","404","409","413","415","500","503")
                        : media ? switch (op.getOperationId()) {
                            case "BusinessMediaController_upload" ->
                                List.of("400","401","403","404","409","413","500","503");
                            case "BusinessMediaController_delete" ->
                                List.of("400","401","403","404","409","500");
                            case "BusinessMediaController_content" ->
                                List.of("400","401","403","404","409","500","503");
                            default -> throw new IllegalStateException("未知经营媒体接口");
                        }
                        : consumerMedia ? (op.getOperationId().endsWith("uploadImage")
                            ? List.of("400","401","413","500","503")
                            : List.of("400","401","403","404","409","500","503"))
                        : issueEventTicket ? List.of("401", "403", "500", "503")
                        : subscribeAdminEvents ? List.of("400", "401", "403", "500", "503")
                        : List.of("400", "401", "403", "500", "503");
                for (String code : codes)
                    op.getResponses().addApiResponse(code, new ApiResponse().description(switch (code) {
                        case "400" -> internalAudit ? "审计参数或幂等键无效" : internalMedia ? "媒体命令参数或幂等键无效" : media || consumerMedia ? "请求参数错误" : subscribeAdminEvents ? "票据参数缺失或格式无效" : "分页参数无效";
                        case "401" -> internalAudit || internalMedia ? "服务签名无效或重放" : media || consumerMedia ? "登录无效或已过期" : "会话失效或账号停用";
                        case "403" -> internalAudit ? "缺少服务范围或动作不归属调用域" : internalMedia ? "缺少媒体服务范围或媒体不属于商户" : media ? "经营媒体不属于当前商户或账号不可编辑" : subscribeAdminEvents ? "事件票据无效或已过期" : "缺少权限或必须先改密";
                        case "404" -> consumerMedia ? "媒体资产不存在" : "经营媒体不存在";
                        case "409" -> consumerMedia ? "媒体资产已绑定" : media || internalMedia ? "媒体已绑定、过期或幂等冲突" : "幂等内容冲突";
                        case "413" -> internalAudit || internalMedia ? "请求体过大" : "文件过大";
                        case "415" -> "需要JSON正文";
                        case "503" -> internalAudit ? "服务防重放存储不可用"
                                : internalMedia ? "服务防重放或对象存储不可用"
                                : media || consumerMedia ? "身份或对象存储暂不可用" : issueEventTicket || subscribeAdminEvents ? "身份或实时连接存储不可用" : "身份服务不可用";
                        default -> "服务器内部错误";
                    }).content(new Content().addMediaType("application/json", new MediaType()
                        .schema(new Schema<>().$ref("#/components/schemas/ErrorResult")))));
            }));
        };
    }

    @Bean public java.time.Clock businessClock() {
        return java.time.Clock.systemDefaultZone();
    }
}
