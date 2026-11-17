package com.roamly.content.controller;

import com.roamly.content.service.CommentLikeService;
import com.roamly.content.utils.converter.IdUtils;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequestMapping("/v1/comments")
@Tag(name = "动态评论")
@SecurityRequirement(name = "BearerAuth")
public class CommentLikeController {
    private final CommentLikeService service;
    public CommentLikeController(CommentLikeService service) { this.service = service; }

    @PutMapping("/{commentId}/like")
    @Operation(summary = "点赞评论", operationId = "likeComment")
    @ApiResponses(@ApiResponse(responseCode = "204", description = "点赞成功"))
    public ResponseEntity<Void> like(
            @Parameter(description = "评论 ID", required = true) @PathVariable String commentId) {
        log.info("[评论点赞] 点赞请求，commentId={}", commentId);
        service.like(IdUtils.parse(commentId, "commentId"));
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{commentId}/like")
    @Operation(summary = "取消评论点赞", operationId = "unlikeComment")
    @ApiResponses(@ApiResponse(responseCode = "204", description = "取消成功"))
    public ResponseEntity<Void> unlike(
            @Parameter(description = "评论 ID", required = true) @PathVariable String commentId) {
        log.info("[评论点赞] 取消请求，commentId={}", commentId);
        service.unlike(IdUtils.parse(commentId, "commentId"));
        return ResponseEntity.noContent().build();
    }
}
