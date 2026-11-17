package com.roamly.content.controller;

import com.roamly.content.result.CursorPageResult;
import com.roamly.content.result.Result;
import com.roamly.content.service.PostFeedService;
import com.roamly.content.utils.converter.IdUtils;
import com.roamly.content.vo.PostCardVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 提供门店关联探店动态的公开读取接口。 */
@Validated
@RestController
@Tag(name = "门店动态")
public class ShopPostController {
    private final PostFeedService feeds;

    public ShopPostController(PostFeedService feeds) {
        this.feeds = feeds;
    }

    /** 查询活动门店关联的正常探店动态；匿名可读，携带的会话必须有效。 */
    @GetMapping("/v1/shops/{shopId}/posts")
    @SecurityRequirements
    @Operation(summary = "查询门店探店动态", operationId = "listShopPosts")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "404", description = "门店不存在或已停用")
    })
    public Result<CursorPageResult<PostCardVO>> list(
            @Parameter(description = "门店 ID", required = true) @PathVariable String shopId,
            @Parameter(description = "上一页返回的不透明时间游标")
            @RequestParam(required = false) @Min(0) Long cursor,
            @Parameter(description = "同一时间游标内偏移量")
            @RequestParam(defaultValue = "0") @Min(0) int offset,
            @Parameter(description = "每次条数，1 到 20")
            @RequestParam(defaultValue = "10") @Min(1) @Max(20) int size) {
        return Result.ok(feeds.listShopPosts(IdUtils.parse(shopId, "shopId"), cursor, offset, size));
    }
}
