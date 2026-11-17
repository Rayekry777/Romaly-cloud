package com.roamly.content.controller;

import com.roamly.content.result.PageResult;
import com.roamly.content.result.Result;
import com.roamly.content.service.PostLikeService;
import com.roamly.content.utils.converter.IdUtils;
import com.roamly.content.vo.UserVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequestMapping("/v1/posts")
@Tag(name = "动态")
public class PostLikeController {
    private final PostLikeService service;
    public PostLikeController(PostLikeService service) { this.service = service; }

    @PutMapping("/{postId}/like")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "点赞动态", operationId = "likePost")
    @ApiResponses(@ApiResponse(responseCode = "204", description = "点赞成功"))
    public ResponseEntity<Void> like(
            @Parameter(description = "动态 ID", required = true) @PathVariable String postId) {
        log.info("[动态点赞] 点赞请求，postId={}", postId);
        service.like(IdUtils.parse(postId, "postId"));
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{postId}/like")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "取消动态点赞", operationId = "unlikePost")
    @ApiResponses(@ApiResponse(responseCode = "204", description = "取消成功"))
    public ResponseEntity<Void> unlike(
            @Parameter(description = "动态 ID", required = true) @PathVariable String postId) {
        log.info("[动态点赞] 取消请求，postId={}", postId);
        service.unlike(IdUtils.parse(postId, "postId"));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{postId}/likes")
    @SecurityRequirements
    @Operation(summary = "查询动态点赞用户", operationId = "listPostLikes")
    @ApiResponses(@ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true))
    public Result<PageResult<UserVO>> list(
            @Parameter(description = "动态 ID", required = true) @PathVariable String postId,
            @Parameter(description = "页码，从 1 开始") @RequestParam(defaultValue = "1") @Min(1) int page,
            @Parameter(description = "每页条数，1 到 100")
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int size) {
        return Result.ok(service.list(IdUtils.parse(postId, "postId"), page, size));
    }
}
