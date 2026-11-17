package com.roamly.content.controller;

import com.roamly.content.dto.PostCreateDTO;
import com.roamly.content.dto.PostUpdateDTO;
import com.roamly.content.service.PostService;
import com.roamly.content.utils.converter.IdUtils;
import com.roamly.content.result.Result;
import com.roamly.content.vo.PostDetailVO;
import com.roamly.content.vo.IdVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import jakarta.validation.Valid;

/** 提供动态详情查询和作者维护接口。 */
@Slf4j
@RestController
@RequestMapping("/v1/posts")
@Tag(name = "动态")
public class PostController {
    private final PostService service;

    public PostController(PostService service) {
        this.service = service;
    }

    /** 发布普通或探店动态，并返回字符串资源ID。 */
    @PostMapping
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "发布动态", operationId = "createPost")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "创建成功", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "参数或业务规则错误"),
            @ApiResponse(responseCode = "401", description = "消费者未登录或会话无效"),
            @ApiResponse(responseCode = "403", description = "媒体不属于当前消费者"),
            @ApiResponse(responseCode = "404", description = "分区、门店或媒体不存在"),
            @ApiResponse(responseCode = "409", description = "媒体状态冲突"),
            @ApiResponse(responseCode = "500", description = "发布配置或持久化失败"),
            @ApiResponse(responseCode = "503", description = "身份、门店或媒体服务暂不可用")
    })
    public ResponseEntity<Result<IdVO>> createPost(@Valid @RequestBody PostCreateDTO value) {
        log.info("[动态发布] 创建请求，shopVisit={}，mediaCount={}",
                value.shopVisit(), value.mediaIds().size());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Result.ok(new IdVO(service.create(value).toString())));
    }

    /** 返回可见动态详情；匿名可读，携带的消费者会话必须有效。 */
    @GetMapping("/{postId}")
    @SecurityRequirements
    @Operation(summary = "查询动态详情", operationId = "getPost")
    @ApiResponses(@ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true))
    public Result<PostDetailVO> getPost(
            @Parameter(description = "动态 ID", required = true) @PathVariable String postId) {
        return Result.ok(service.get(IdUtils.parse(postId, "postId")));
    }

    /** 完整替换当前消费者发布的动态内容、位置和媒体顺序。 */
    @PutMapping("/{postId}")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "更新动态", operationId = "updatePost")
    @ApiResponses(@ApiResponse(responseCode = "200", description = "更新成功", useReturnTypeSchema = true))
    public Result<PostDetailVO> updatePost(
            @Parameter(description = "动态 ID", required = true) @PathVariable String postId,
            @Valid @RequestBody PostUpdateDTO request) {
        log.info("[动态维护] 更新请求，postId={}", postId);
        return Result.ok(service.update(IdUtils.parse(postId, "postId"), request));
    }

    /** 逻辑删除当前消费者发布的可见动态。 */
    @DeleteMapping("/{postId}")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "删除动态", operationId = "deletePost")
    @ApiResponses(@ApiResponse(responseCode = "204", description = "删除成功"))
    public ResponseEntity<Void> deletePost(
            @Parameter(description = "动态 ID", required = true) @PathVariable String postId) {
        log.info("[动态维护] 删除请求，postId={}", postId);
        service.delete(IdUtils.parse(postId, "postId"));
        return ResponseEntity.noContent().build();
    }
}
