package com.roamly.support.config;

import com.roamly.support.result.SupportErrorResult;
import com.roamly.support.result.SupportFieldError;

import com.roamly.support.result.PageResult;
import com.roamly.support.result.Result;
import com.roamly.support.vo.CustomerServiceAttachmentVO;
import com.roamly.support.vo.CustomerServiceMessageVO;
import com.roamly.support.vo.CustomerServiceMessagePageVO;
import com.roamly.support.vo.CustomerServiceTagVO;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.support.dto.CustomerServiceCreateDTO;
import com.roamly.support.dto.CustomerServiceTagUpdateDTO;
import com.roamly.support.dto.CustomerServiceQuickReplyDTO;
import com.roamly.support.vo.CustomerServiceQuickReplyVO;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 固定support文档身份并按环境收敛文档入口。 */
@Configuration
public class SupportWebConfiguration implements WebMvcConfigurer {
    private final Environment environment;

    public SupportWebConfiguration(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(notFound()).addPathPatterns("/swagger-ui/**", "/swagger-ui.html");
        if (environment.matchesProfiles("prod")) {
            registry.addInterceptor(notFound())
                    .addPathPatterns("/doc.html", "/webjars/**", "/v3/api-docs", "/v3/api-docs/**");
        }
    }

    private static HandlerInterceptor notFound() {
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
        registry.addResourceHandler("/doc.html")
                .addResourceLocations("classpath:/META-INF/resources/");
        registry.addResourceHandler("/webjars/**")
                .addResourceLocations("classpath:/META-INF/resources/webjars/");
    }

    /** 声明稳定的公开与内部调用安全方案。 */
    @Bean
    public OpenAPI supportOpenApi() {
        return new OpenAPI().info(new Info().title("Roamly support API").version("1.0.0"))
                .servers(List.of(new Server().url("/api")))
                .components(new Components()
                        .addSecuritySchemes("BearerAuth", new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("opaque"))
                        .addSecuritySchemes("ServiceIdentity", new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER)
                                .name("X-Roamly-Service-Token")));
    }

    /** 显式注册客服响应模型，避免泛型扫描顺序影响运行时文档。 */
    @Bean
    public OpenApiCustomizer supportSchemas() {
        return api -> {
            for (Class<?> schema : List.of(
                    SupportErrorResult.class, SupportFieldError.class,
                    Result.class, PageResult.class, CustomerServiceTicketVO.class,
                    CustomerServiceCreateDTO.class,
                    CustomerServiceTagUpdateDTO.class,
                    CustomerServiceQuickReplyDTO.class,
                    CustomerServiceMessageVO.class, CustomerServiceMessagePageVO.class,
                    CustomerServiceAttachmentVO.class,
                    CustomerServiceQuickReplyVO.class,
                    CustomerServiceTagVO.class)) {
                ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(schema))
                        .referencedSchemas.forEach(api.getComponents()::addSchemas);
            }
        };
    }
}
