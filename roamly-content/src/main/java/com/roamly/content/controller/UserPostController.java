package com.roamly.content.controller;

import com.roamly.content.result.PageResult;
import com.roamly.content.result.Result;
import com.roamly.content.service.PostFeedService;
import com.roamly.content.utils.converter.IdUtils;
import com.roamly.content.vo.PostCardVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 提供当前消费者及指定用户的动态页。 */
@Validated
@RestController
@Tag(name = "用户动态")
public class UserPostController {
    private final PostFeedService feeds;

    public UserPostController(PostFeedService feeds) {
        this.feeds = feeds;
    }

    /** 查询当前消费者自己的正常动态。 */
    @GetMapping("/v1/users/me/posts")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "查询我的动态", operationId = "listMyPosts")
    @ApiResponses(@ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true))
    public Result<PageResult<PostCardVO>> mine(
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int size) {
        return Result.ok(feeds.listMyPosts(page, size));
    }

    /** 查询存在用户的正常动态；匿名可读，携带的会话必须有效。 */
    @GetMapping("/v1/users/{userId}/posts")
    @SecurityRequirements
    @Operation(summary = "查询用户动态", operationId = "listUserPosts")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "404", description = "用户不存在")
    })
    public Result<PageResult<PostCardVO>> user(
            @Parameter(description = "用户 ID", required = true) @PathVariable String userId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int size) {
        return Result.ok(feeds.listUserPosts(IdUtils.parse(userId, "userId"), page, size));
    }
}
