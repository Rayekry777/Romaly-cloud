package com.roamly.content.config;

import com.roamly.content.dto.CommentCreateDTO;
import com.roamly.content.result.CursorPageResult;
import com.roamly.content.result.ErrorResult;
import com.roamly.content.result.PageResult;
import com.roamly.content.vo.CommentThreadVO;
import com.roamly.content.vo.CommentVO;
import com.roamly.content.vo.FollowStatusVO;
import com.roamly.content.vo.PostDetailVO;
import com.roamly.content.vo.PostCardVO;
import com.roamly.content.vo.HighlightCommentVO;
import com.roamly.content.vo.PostMediaVO;
import com.roamly.content.vo.SectionDetailVO;
import com.roamly.content.vo.SectionVO;
import com.roamly.content.vo.ShopSummaryVO;
import com.roamly.content.vo.UserVO;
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

/** Defines stable documentation and disables documentation surfaces in production. */
@Configuration
public class ContentWebConfiguration implements WebMvcConfigurer {
    private final Environment environment;
    public ContentWebConfiguration(Environment environment) { this.environment = environment; }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(notFound()).addPathPatterns("/swagger-ui/**", "/swagger-ui.html");
        if (environment.matchesProfiles("prod")) {
            registry.addInterceptor(notFound()).addPathPatterns("/doc.html", "/webjars/**", "/v3/api-docs", "/v3/api-docs/**");
        }
    }
    private static HandlerInterceptor notFound() {
        return new HandlerInterceptor() {
            @Override public boolean preHandle(jakarta.servlet.http.HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response, Object handler) {
                response.setStatus(404); return false;
            }
        };
    }
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/doc.html").addResourceLocations("classpath:/META-INF/resources/");
        registry.addResourceHandler("/webjars/**").addResourceLocations("classpath:/META-INF/resources/webjars/");
    }
    @Bean
    public OpenAPI contentOpenApi() {
        return new OpenAPI().info(new Info().title("Roamly content API").version("1.0.0"))
                .servers(List.of(new Server().url("/api")))
                .components(new Components().addSecuritySchemes("BearerAuth", new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("opaque"))
                        .addSecuritySchemes("ServiceIdentity",new SecurityScheme().type(SecurityScheme.Type.APIKEY)
                            .in(SecurityScheme.In.HEADER).name("X-Roamly-Service-Token")))
                .addSecurityItem(new SecurityRequirement().addList("BearerAuth"));
    }
    @Bean
    public OpenApiCustomizer contentErrors() {
        return api -> {
            for (Class<?> schema : List.of(
                    ErrorResult.class, SectionVO.class, SectionDetailVO.class,
                    FollowStatusVO.class, UserVO.class, PageResult.class,
                    CommentCreateDTO.class, CursorPageResult.class,
                    CommentVO.class, CommentThreadVO.class, PostDetailVO.class,
                    PostCardVO.class, HighlightCommentVO.class,
                    PostMediaVO.class, ShopSummaryVO.class)) {
                ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(schema))
                        .referencedSchemas.forEach(api.getComponents()::addSchemas);
            }
            api.getPaths().forEach((path, item) -> item.readOperations().forEach(operation -> {
                for (String status : List.of("400", "500")) operation.getResponses().putIfAbsent(status,
                        error("请求参数或服务错误"));
                boolean publicOperation = path.equals("/v1/sections")
                        || path.equals("/v1/sections/{sectionId}")
                        || path.equals("/v1/sections/{sectionId}/posts")
                        || path.equals("/v1/users/{userId}/posts")
                        || path.equals("/v1/shops/{shopId}/posts")
                        || path.equals("/v1/feeds/recommended")
                        || path.equals("/v1/posts/{postId}/likes")
                        || "getPost".equals(operation.getOperationId())
                        || "listPostComments".equals(operation.getOperationId())
                        || "listCommentReplies".equals(operation.getOperationId());
                if (publicOperation) {
                    operation.setSecurity(List.of());
                    operation.getResponses().putIfAbsent("401", error("携带的消费者会话无效"));
                    operation.getResponses().putIfAbsent("503", error("消费者认证服务暂不可用"));
                } else {
                    operation.getResponses().putIfAbsent("401", error("消费者登录无效或已过期"));
                    operation.getResponses().putIfAbsent("503", error("消费者认证服务暂不可用"));
                }
                if (path.contains("{sectionId}")) {
                    operation.getResponses().put("404", error("分区不存在或已停用"));
                }
                if (path.contains("{postId}")) {
                    operation.getResponses().put("404", error("动态不存在或已不可见"));
                }
                if (path.equals("/v1/shops/{shopId}/posts")) {
                    operation.getResponses().put("404", error("门店不存在或已停用"));
                }
                if (path.contains("{commentId}")) {
                    operation.getResponses().put("404", error("评论不存在或不可见"));
                }
                if (path.equals("/v1/posts/{postId}/like")) {
                    operation.getResponses().put("409", error("动态状态已变化"));
                }
                if (path.equals("/v1/comments/{commentId}/like")) {
                    operation.getResponses().put("409", error("评论状态不允许点赞操作"));
                }
                if ("createCommentReply".equals(operation.getOperationId())
                        || "deleteComment".equals(operation.getOperationId())) {
                    operation.getResponses().put("409", error("评论状态不允许当前操作"));
                }
                if ("deleteComment".equals(operation.getOperationId())) {
                    operation.getResponses().put("403", error("当前用户不是评论作者"));
                }
                if ("deletePost".equals(operation.getOperationId())) {
                    operation.getResponses().put("403", error("当前用户不是动态作者"));
                    operation.getResponses().put("409", error("动态状态已变化"));
                }
                if ("updatePost".equals(operation.getOperationId())) {
                    operation.getResponses().put("403", error("当前用户不是动态作者"));
                    operation.getResponses().put("409", error("动态或媒体状态已变化"));
                }
            }));
        };
    }
    private ApiResponse error(String description) {
        return new ApiResponse().description(description).content(new Content().addMediaType("application/json",
                new MediaType().schema(new Schema<>().$ref("#/components/schemas/ErrorResult"))));
    }
}
