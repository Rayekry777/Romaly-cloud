package com.roamly.trade.controller;

import com.roamly.trade.service.ConsumerVoucherQueryService;

import com.roamly.trade.result.ErrorResult;
import com.roamly.trade.result.PageResult;
import com.roamly.trade.result.Result;
import com.roamly.trade.utils.converter.IdUtils;
import com.roamly.trade.vo.UserVoucherVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

/** 当前消费者券包，查询保留单体的本人未使用券惰性过期。 */
@RestController @Slf4j
@Tag(name = "团购订单与券包") @SecurityRequirement(name = "BearerAuth")
public class ConsumerVoucherQueryController {
    private final ConsumerVoucherQueryService service;
    public ConsumerVoucherQueryController(ConsumerVoucherQueryService service) { this.service = service; }

    /** 返回本人券包；状态参数大小写不敏感，但非空值不去空格。 */
    @GetMapping("/v1/users/me/vouchers")
    @Operation(summary = "查询我的券包", operationId = "listMyVouchers")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "用户券分页", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "分页或状态无效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者会话失效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "身份或展示权威服务不可用", content = @Content(schema = @Schema(implementation = ErrorResult.class)))})
    public Result<PageResult<UserVoucherVO>> list(
            @Parameter(description = "UNUSED、PARTIALLY_USED、USED、EXPIRED、REFUNDING或REFUNDED") @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int size) {
        log.info("[消费者券包] 查询分页，page={}，size={}", page, size);
        return Result.ok(service.list(status, page, size));
    }

    /** 他人券与不存在券统一返回404，不泄漏券码或资源存在性。 */
    @GetMapping("/v1/users/me/vouchers/{userVoucherId}")
    @Operation(summary = "查询用户券详情", operationId = "getMyVoucher")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "用户券详情", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "用户券ID无效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者会话失效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "用户券不存在或不属于当前用户", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "身份或展示权威服务不可用", content = @Content(schema = @Schema(implementation = ErrorResult.class)))})
    public Result<UserVoucherVO> get(
            @Parameter(description = "用户券ID", required = true) @PathVariable String userVoucherId) {
        Long id = IdUtils.parse(userVoucherId, "userVoucherId");
        log.info("[消费者券包] 查询详情，userVoucherId={}", id);
        return Result.ok(service.get(id));
    }
}
