package com.roamly.product;

import com.ray.dto.BusinessDayHoursDTO;
import com.ray.dto.PlatformSubsidyUpdateDTO;
import com.ray.result.ErrorResult;
import com.ray.vo.ShopSummaryVO;
import com.ray.vo.VoucherPackageItemVO;
import com.ray.vo.VoucherProductCashRuleVO;
import com.ray.vo.VoucherProductDetailVO;
import com.ray.vo.VoucherProductDiscountRuleVO;
import com.ray.vo.VoucherProductMultiUseRuleVO;
import com.ray.vo.VoucherProductSectionVO;
import com.ray.vo.VoucherProductTagVO;
import com.ray.vo.VoucherProductVO;
import com.ray.vo.MerchantVoucherProductVO;
import com.ray.vo.MerchantVoucherPackageItemVO;
import com.ray.vo.BusinessMediaVO;
import com.ray.vo.AdminVoucherReviewDetailVO;
import com.ray.vo.AdminVoucherReviewListItemVO;
import com.roamly.api.product.ProductGlobalOutcomeCommand;
import com.roamly.api.product.ProductPurchaseSnapshot;
import com.roamly.api.product.ProductQuantityCommand;
import com.roamly.api.product.ProductQuantityReceipt;
import com.ray.result.PageResult;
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

/** Defines product OpenAPI and production documentation exposure. */
@Configuration
public class ProductWebConfiguration implements WebMvcConfigurer {
    private final Environment environment;

    public ProductWebConfiguration(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(notFound()).addPathPatterns("/swagger-ui/**", "/swagger-ui.html");
        if (environment.matchesProfiles("prod")) {
            registry.addInterceptor(notFound()).addPathPatterns(
                    "/doc.html", "/webjars/**", "/v3/api-docs", "/v3/api-docs/**");
        }
    }

    private static HandlerInterceptor notFound() {
        return new HandlerInterceptor() {
            @Override public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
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
    public OpenAPI productOpenApi() {
        return new OpenAPI().info(new Info().title("Roamly product API").version("1.0.0"))
                .servers(List.of(new Server().url("/api")))
                .components(new Components().addSecuritySchemes("BearerAuth", new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("opaque"))
                        .addSecuritySchemes("ServiceIdentity", new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER)
                                .name("X-Roamly-Service-Token")));
    }

    @Bean
    public OpenApiCustomizer productErrors() {
        return api -> {
            for (Class<?> schema : List.of(ErrorResult.class, VoucherProductVO.class,
                    VoucherProductDetailVO.class, VoucherPackageItemVO.class,
                    VoucherProductSectionVO.class, VoucherProductTagVO.class,
                    VoucherProductCashRuleVO.class, VoucherProductDiscountRuleVO.class,
                    VoucherProductMultiUseRuleVO.class, ShopSummaryVO.class,
                    BusinessDayHoursDTO.class, MerchantVoucherProductVO.class,
                    MerchantVoucherPackageItemVO.class, BusinessMediaVO.class, PageResult.class,
                    PlatformSubsidyUpdateDTO.class, AdminVoucherReviewListItemVO.class,
                    AdminVoucherReviewDetailVO.class, ProductPurchaseSnapshot.class,
                    ProductQuantityCommand.class, ProductQuantityReceipt.class,
                    ProductGlobalOutcomeCommand.class,
                    com.roamly.api.product.ProductShopApplicability.class)) {
                ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(schema))
                        .referencedSchemas.forEach(api.getComponents()::addSchemas);
            }
            api.getPaths().forEach((path, item) -> item.readOperations().forEach(operation -> {
                operation.setSecurity(path.startsWith("/internal/")
                        ? List.of(new SecurityRequirement().addList("ServiceIdentity"))
                        : path.startsWith("/v1/merchant/") || path.startsWith("/v1/admin/")
                        ? List.of(new SecurityRequirement().addList("BearerAuth")) : List.of());
                operation.getResponses().putIfAbsent("400", error("请求参数错误"));
                operation.getResponses().putIfAbsent("404", error("门店或商品不存在"));
                operation.getResponses().putIfAbsent("500", error("服务器内部错误"));
                operation.getResponses().putIfAbsent("503", error("权威依赖暂不可用"));
                if (path.startsWith("/v1/admin/")) {
                    operation.getResponses().putIfAbsent("401", error("管理员登录无效或已过期"));
                    operation.getResponses().putIfAbsent("403", error("当前管理员无团购券审核权限"));
                }
            }));
        };
    }

    private ApiResponse error(String description) {
        return new ApiResponse().description(description).content(new Content().addMediaType(
                "application/json", new MediaType().schema(
                        new Schema<>().$ref("#/components/schemas/ErrorResult"))));
    }
}
