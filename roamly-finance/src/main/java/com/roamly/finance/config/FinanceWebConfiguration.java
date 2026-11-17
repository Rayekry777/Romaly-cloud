package com.roamly.finance.config;

import com.roamly.finance.result.FinanceErrorResult;
import com.roamly.finance.result.FinanceFieldError;

import com.roamly.api.finance.PaymentCaptureCommand;
import com.roamly.api.finance.PaymentCaptureReceipt;
import com.roamly.api.finance.PaymentResolutionReceipt;
import com.roamly.api.finance.RedemptionRecognitionCommand;
import com.roamly.api.finance.RedemptionRecognitionReceipt;
import com.roamly.api.finance.RedemptionReversalCommand;
import com.roamly.api.finance.RedemptionReversalReceipt;
import com.roamly.api.finance.RedemptionFinancialContext;
import com.roamly.api.finance.RedemptionFinancialContextQuery;
import com.roamly.api.support.SupportRefundContext;
import com.roamly.api.support.SupportRefundContextQuery;
import com.roamly.api.support.MerchantSupportRefundContextQuery;
import com.roamly.finance.dto.ConsumerRefundDTO;
import com.roamly.finance.dto.AdminRefundDTO;
import com.roamly.finance.dto.MerchantRefundDTO;
import com.roamly.finance.dto.VoucherRefundDTO;
import com.roamly.finance.result.PageResult;
import com.roamly.finance.result.Result;
import com.roamly.finance.vo.RefundTimelineEventVO;
import com.roamly.finance.vo.CommissionRuleVO;
import com.roamly.finance.vo.FundLedgerEntryVO;
import com.roamly.finance.vo.MerchantFinanceSummaryVO;
import com.roamly.finance.vo.MerchantTodayFinanceVO;
import com.roamly.finance.vo.ServiceFeePolicyVO;
import com.roamly.finance.vo.VoucherRefundItemVO;
import com.roamly.finance.vo.VoucherRefundVO;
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
import org.springframework.core.env.Environment;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 配置finance的内部OpenAPI与开发文档入口。 */
@Configuration
public class FinanceWebConfiguration implements WebMvcConfigurer {
    private final Environment environment;

    public FinanceWebConfiguration(Environment environment) {
        this.environment = environment;
    }

    @Bean
    public OpenAPI financeOpenApi() {
        return new OpenAPI().info(new Info().title("Roamly finance API").version("1.0.0"))
                .servers(List.of(new Server().url("/api")))
                .components(new Components().addSecuritySchemes("BearerAuth", new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("opaque"))
                        .addSecuritySchemes("ServiceIdentity", new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER)
                                .name("X-Roamly-Service-Token")));
    }

    /** 补齐内部支付命令的稳定模型、安全声明和错误响应。 */
    @Bean
    public OpenApiCustomizer financeContracts() {
        return api -> {
            for (Class<?> schema : List.of(PaymentCaptureCommand.class,
                    PaymentCaptureReceipt.class, PaymentResolutionReceipt.class,
                    RedemptionRecognitionCommand.class, RedemptionRecognitionReceipt.class,
                    RedemptionReversalCommand.class, RedemptionReversalReceipt.class,
                    RedemptionFinancialContext.class, RedemptionFinancialContextQuery.class,
                    ConsumerRefundDTO.class, AdminRefundDTO.class, MerchantRefundDTO.class,
                    VoucherRefundDTO.class, Result.class,
                    PageResult.class, RefundTimelineEventVO.class,
                    CommissionRuleVO.class, FundLedgerEntryVO.class,
                    MerchantFinanceSummaryVO.class, MerchantTodayFinanceVO.class,
                    ServiceFeePolicyVO.class,
                    SupportRefundContext.class, SupportRefundContextQuery.class,
                    MerchantSupportRefundContextQuery.class,
                    VoucherRefundItemVO.class, VoucherRefundVO.class,
                    FinanceErrorResult.class,
                    FinanceFieldError.class)) {
                ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(schema))
                        .referencedSchemas.forEach(api.getComponents()::addSchemas);
            }
            api.getPaths().forEach((path, item) -> item.readOperations().forEach(operation -> {
                operation.setSecurity(path.startsWith("/internal/")
                        ? List.of(new SecurityRequirement().addList("ServiceIdentity"))
                        : List.of(new SecurityRequirement().addList("BearerAuth")));
                ensureError(operation.getResponses(), "400", "请求参数或幂等键无效");
                ensureError(operation.getResponses(), "401", "服务身份无效或请求重放");
                ensureError(operation.getResponses(), "403", "调用范围不允许");
                ensureError(operation.getResponses(), "409", "支付事实或幂等冲突");
                ensureError(operation.getResponses(), "500", "服务器内部错误");
                ensureError(operation.getResponses(), "503", "防重放存储暂不可用");
                if (path.equals("/internal/v1/redemptions/financial-contexts")) {
                    ensureError(operation.getResponses(), "413", "正文超过16KiB");
                }
            }));
        };
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(notFound()).addPathPatterns("/swagger-ui/**", "/swagger-ui.html");
        if (environment.matchesProfiles("prod")) {
            registry.addInterceptor(notFound()).addPathPatterns(
                    "/doc.html", "/webjars/**", "/v3/api-docs", "/v3/api-docs/**");
        }
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/doc.html")
                .addResourceLocations("classpath:/META-INF/resources/");
        registry.addResourceHandler("/webjars/**")
                .addResourceLocations("classpath:/META-INF/resources/webjars/");
    }

    private HandlerInterceptor notFound() {
        return new HandlerInterceptor() {
            @Override
            public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response, Object handler) {
                response.setStatus(404);
                return false;
            }
        };
    }

    private ApiResponse error(String description) {
        return new ApiResponse().description(description).content(new Content().addMediaType(
                "application/json", new MediaType().schema(
                        new Schema<>().$ref("#/components/schemas/FinanceErrorResult"))));
    }

    private void ensureError(io.swagger.v3.oas.models.responses.ApiResponses responses,
            String status, String description) {
        ApiResponse response = responses.computeIfAbsent(status, ignored -> error(description));
        if (response.getContent() == null || response.getContent().isEmpty()) {
            response.setContent(error(description).getContent());
        }
    }
}
