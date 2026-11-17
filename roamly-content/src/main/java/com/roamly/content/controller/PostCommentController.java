package com.roamly.content.controller;

import com.roamly.content.dto.CommentCreateDTO;
import com.roamly.content.result.CursorPageResult;
import com.roamly.content.result.Result;
import com.roamly.content.service.PostCommentService;
import com.roamly.content.utils.converter.IdUtils;
import com.roamly.content.vo.CommentThreadVO;
import com.roamly.content.vo.CommentVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Exposes monolith-compatible root comment, reply and logical-delete operations. */
@Slf4j
@RestController
@RequestMapping("/v1")
@Tag(name = "动态评论")
public class PostCommentController {
    private final PostCommentService service;
    public PostCommentController(PostCommentService service) { this.service = service; }

    @GetMapping("/posts/{postId}/comments")
    @SecurityRequirements
    @Operation(summary = "查询动态评论", operationId = "listPostComments")
    @ApiResponses(@ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true))
    public Result<CursorPageResult<CommentThreadVO>> listComments(
            @Parameter(description = "动态 ID", required = true) @PathVariable String postId,
            @Parameter(description = "根评论排序", schema = @Schema(allowableValues = {"HOT", "LATEST"}))
            @RequestParam(defaultValue = "HOT") String sort,
            @Parameter(description = "服务端排序游标") @RequestParam(required = false) Long cursor,
            @Parameter(description = "同排序值偏移量") @RequestParam(defaultValue = "0") @Min(0) @Max(1000) int offset,
            @Parameter(description = "每页条数，1 到 20") @RequestParam(defaultValue = "10") @Min(1) @Max(20) int size) {
        return Result.ok(service.listThreads(IdUtils.parse(postId, "postId"), sort, cursor, offset, size));
    }

    @PostMapping("/posts/{postId}/comments")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "发布动态评论", operationId = "createPostComment")
    @ApiResponses(@ApiResponse(responseCode = "201", description = "创建成功", useReturnTypeSchema = true))
    public ResponseEntity<Result<CommentVO>> createComment(
            @Parameter(description = "动态 ID", required = true) @PathVariable String postId,
            @Valid @RequestBody CommentCreateDTO request) {
        log.info("[动态评论] 发布根评论，postId={}", postId);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Result.ok(service.createRoot(IdUtils.parse(postId, "postId"), request.content())));
    }

    @GetMapping("/comments/{commentId}/replies")
    @SecurityRequirements
    @Operation(summary = "查询评论回复", operationId = "listCommentReplies")
    @ApiResponses(@ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true))
    public Result<CursorPageResult<CommentVO>> listReplies(
            @Parameter(description = "评论 ID", required = true) @PathVariable String commentId,
            @Parameter(description = "创建时间游标") @RequestParam(required = false) Long cursor,
            @Parameter(description = "同创建时间偏移量") @RequestParam(defaultValue = "0") @Min(0) @Max(1000) int offset,
            @Parameter(description = "每页条数，1 到 50") @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return Result.ok(service.listReplies(IdUtils.parse(commentId, "commentId"), cursor, offset, size));
    }

    @PostMapping("/comments/{commentId}/replies")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "回复评论", operationId = "createCommentReply")
    @ApiResponses(@ApiResponse(responseCode = "201", description = "创建成功", useReturnTypeSchema = true))
    public ResponseEntity<Result<CommentVO>> createReply(
            @Parameter(description = "直接回复目标评论 ID", required = true) @PathVariable String commentId,
            @Valid @RequestBody CommentCreateDTO request) {
        log.info("[动态评论] 发布回复，commentId={}", commentId);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Result.ok(service.createReply(IdUtils.parse(commentId, "commentId"), request.content())));
    }

    @DeleteMapping("/comments/{commentId}")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "删除评论", operationId = "deleteComment")
    @ApiResponses(@ApiResponse(responseCode = "204", description = "删除成功"))
    public ResponseEntity<Void> delete(
            @Parameter(description = "评论 ID", required = true) @PathVariable String commentId) {
        log.info("[动态评论] 删除请求，commentId={}", commentId);
        service.delete(IdUtils.parse(commentId, "commentId"));
        return ResponseEntity.noContent().build();
    }
}
