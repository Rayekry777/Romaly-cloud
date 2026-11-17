package com.roamly.content.controller;

import com.roamly.content.result.CursorPageResult;
import com.roamly.content.result.Result;
import com.roamly.content.service.PostFeedService;
import com.roamly.content.vo.PostCardVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 提供推荐和关注动态信息流。 */
@Validated
@RestController
@Tag(name = "动态信息流")
public class FeedController {
    private final PostFeedService feeds;

    public FeedController(PostFeedService feeds) {
        this.feeds = feeds;
    }

    /** 查询城市推荐动态；完整坐标由merchant解析并只用于区县软加权。 */
    @GetMapping("/v1/feeds/recommended")
    @SecurityRequirements
    @Operation(summary = "查询推荐动态", operationId = "listRecommendedFeed")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "404", description = "城市不存在或已停用")
    })
    public Result<CursorPageResult<PostCardVO>> recommended(
            @Parameter(description = "浏览城市编码；提交完整真实坐标时由服务端解析结果覆盖",
                    required = true)
            @RequestParam @NotBlank @Size(max = 16) String cityCode,
            @Parameter(description = "上一页返回的不透明热度游标")
            @RequestParam(required = false) @Min(0) Long cursor,
            @Parameter(description = "同一热度游标内偏移量")
            @RequestParam(defaultValue = "0") @Min(0) @Max(1000) int offset,
            @Parameter(description = "每次条数，1 到 20")
            @RequestParam(defaultValue = "10") @Min(1) @Max(20) int size,
            @Parameter(description = "真实定位经度（GCJ-02），需与纬度同时提交")
            @RequestParam(required = false) @DecimalMin("-180.0") @DecimalMax("180.0") Double longitude,
            @Parameter(description = "真实定位纬度（GCJ-02），需与经度同时提交")
            @RequestParam(required = false) @DecimalMin("-90.0") @DecimalMax("90.0") Double latitude) {
        return Result.ok(feeds.listRecommendedFeed(
                cityCode, longitude, latitude, cursor, offset, size));
    }

    /** 查询当前消费者关注作者发布的正常动态。 */
    @GetMapping("/v1/feeds/following")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "查询关注动态", operationId = "listFollowingFeed")
    @ApiResponses(@ApiResponse(responseCode = "200", description = "查询成功",
            useReturnTypeSchema = true))
    public Result<CursorPageResult<PostCardVO>> following(
            @Parameter(description = "上一页返回的不透明时间游标")
            @RequestParam(required = false) @Min(0) Long cursor,
            @Parameter(description = "同一时间游标内偏移量")
            @RequestParam(defaultValue = "0") @Min(0) @Max(1000) int offset,
            @Parameter(description = "每次条数，1 到 20")
            @RequestParam(defaultValue = "10") @Min(1) @Max(20) int size) {
        return Result.ok(feeds.listFollowingFeed(cursor, offset, size));
    }
}
