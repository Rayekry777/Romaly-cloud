package com.ray.controller;

import com.ray.dto.PostUpdateDTO;
import com.ray.service.PostService;
import com.ray.utils.converter.IdUtils;
import com.ray.result.Result;
import com.ray.vo.PostDetailVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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
