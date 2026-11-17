package com.roamly.trade.config;

import com.roamly.trade.dto.VoucherOrderCreateDTO;
import com.roamly.trade.dto.VoucherPaymentDTO;
import com.roamly.trade.dto.VoucherRedemptionPreviewDTO;
import com.roamly.trade.dto.VoucherQrTokenPreviewDTO;
import com.roamly.trade.dto.VoucherRedemptionConfirmDTO;
import com.roamly.trade.result.ErrorResult;
import com.roamly.trade.vo.VoucherOrderConfirmationVO;
import com.roamly.trade.vo.VoucherOrderVO;
import com.roamly.trade.vo.VoucherRedemptionPreviewVO;
import com.roamly.trade.vo.VoucherQrTokenVO;
import com.roamly.trade.vo.VoucherRedemptionVO;
import com.roamly.trade.vo.RedemptionIncomeBreakdownVO;
import com.roamly.api.trade.RefundReservationCommand;
import com.roamly.api.trade.RefundReservationReceipt;
import com.roamly.api.trade.ManagedRefundReservationCommand;
import com.roamly.api.trade.RefundVoucherSnapshot;
import com.roamly.api.trade.RefundDecisionCommand;
import com.roamly.api.trade.RefundDecisionReceipt;
import com.roamly.api.trade.RefundDecisionVoucher;
import com.roamly.api.trade.MerchantDailyRedemptionSummary;
import com.roamly.api.support.SupportTradeContext;
import com.roamly.api.support.SupportTradeContextQuery;
import com.roamly.api.support.MerchantSupportTradeContextQuery;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.*;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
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
            .components(new Components()
                .addSecuritySchemes("BearerAuth", new SecurityScheme()
                    .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("opaque"))
                .addSecuritySchemes("ServiceIdentity",new SecurityScheme()
                    .type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER)
                    .name("X-Roamly-Service-Token")));
    }
    @Bean public OpenApiCustomizer tradeContracts() {
        return api -> {
            for (Class<?> schema : List.of(ErrorResult.class, VoucherOrderCreateDTO.class, VoucherPaymentDTO.class,
                    VoucherRedemptionPreviewDTO.class, VoucherOrderConfirmationVO.class, VoucherOrderVO.class,
                    VoucherQrTokenPreviewDTO.class, VoucherRedemptionConfirmDTO.class,
                    VoucherRedemptionPreviewVO.class, VoucherQrTokenVO.class,
                    VoucherRedemptionVO.class, RedemptionIncomeBreakdownVO.class,
                    RefundReservationCommand.class, ManagedRefundReservationCommand.class,
                    RefundReservationReceipt.class,
                    RefundVoucherSnapshot.class, RefundDecisionCommand.class,
                    RefundDecisionReceipt.class, RefundDecisionVoucher.class,
                    MerchantDailyRedemptionSummary.class, SupportTradeContext.class,
                    SupportTradeContextQuery.class, MerchantSupportTradeContextQuery.class)) {
                ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(schema))
                        .referencedSchemas.forEach(api.getComponents()::addSchemas);
            }
            api.getPaths().forEach((path, item) -> item.readOperations().forEach(operation -> {
                operation.setSecurity(path.startsWith("/internal/")
                        ? List.of(new io.swagger.v3.oas.models.security.SecurityRequirement()
                                .addList("ServiceIdentity"))
                        : List.of(new io.swagger.v3.oas.models.security.SecurityRequirement()
                                .addList("BearerAuth")));
                if (!path.startsWith("/internal/")) {
                    operation.getResponses().putIfAbsent("400", error("请求参数错误"));
                    operation.getResponses().putIfAbsent("401", error(path.startsWith("/v1/merchant/")
                            ? "商户登录无效或已过期" : "消费者登录无效或已过期"));
                    operation.getResponses().putIfAbsent("500", error("服务器内部错误"));
                    operation.getResponses().putIfAbsent("503", error("权威依赖暂不可用"));
                }
            }));
        };
    }

    private ApiResponse error(String description) {
        return new ApiResponse().description(description).content(new Content().addMediaType(
                "application/json", new MediaType().schema(
                        new Schema<>().$ref("#/components/schemas/ErrorResult"))));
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
