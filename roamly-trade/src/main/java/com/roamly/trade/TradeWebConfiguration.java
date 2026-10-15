package com.roamly.trade;

import io.swagger.v3.oas.models.*;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.List;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;

/** 配置trade内部OpenAPI和开发文档入口。 */
@Configuration
public class TradeWebConfiguration implements WebMvcConfigurer {
    private final Environment environment;
    public TradeWebConfiguration(Environment environment) { this.environment=environment; }
    @Bean public OpenAPI tradeOpenApi() {
        return new OpenAPI().info(new Info().title("Roamly trade API").version("1.0.0"))
            .servers(List.of(new io.swagger.v3.oas.models.servers.Server().url("/api")))
            .components(new Components().addSecuritySchemes("ServiceIdentity",new SecurityScheme()
                .type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER).name("X-Roamly-Service-Token")));
    }
    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(notFound()).addPathPatterns("/swagger-ui/**","/swagger-ui.html");
        if(environment.matchesProfiles("prod")) registry.addInterceptor(notFound())
            .addPathPatterns("/doc.html","/webjars/**","/v3/api-docs","/v3/api-docs/**");
    }
    @Override public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/doc.html").addResourceLocations("classpath:/META-INF/resources/");
        registry.addResourceHandler("/webjars/**").addResourceLocations("classpath:/META-INF/resources/webjars/");
    }
    private HandlerInterceptor notFound() { return new HandlerInterceptor() {
        @Override public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                jakarta.servlet.http.HttpServletResponse response,Object handler) { response.setStatus(404);return false; }
    }; }
}
