package com.ray.controller;

import com.ray.service.PostService;
import com.ray.utils.converter.IdUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 提供动态主体的作者维护接口。 */
@Slf4j
@RestController
@RequestMapping("/v1/posts")
@Tag(name = "动态")
public class PostController {
    private final PostService service;

    public PostController(PostService service) {
        this.service = service;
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
