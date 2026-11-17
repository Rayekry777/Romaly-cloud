package com.roamly.trade.controller;

import com.roamly.trade.service.ConsumerOrderQueryService;

import com.roamly.trade.result.ErrorResult;
import com.roamly.trade.result.PageResult;
import com.roamly.trade.result.Result;
import com.roamly.trade.vo.VoucherOrderVO;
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

/** 消费者订单列表；调用方不能指定其他用户ID。 */
@RestController @Slf4j
@Tag(name = "团购订单与券包") @SecurityRequirement(name = "BearerAuth")
public class ConsumerOrderQueryController {
    private final ConsumerOrderQueryService service;
    public ConsumerOrderQueryController(ConsumerOrderQueryService service) { this.service = service; }

    /** 返回当前用户订单，退款售后筛选为聚合页签。 */
    @GetMapping("/v1/users/me/orders")
    @Operation(summary = "查询我的团购订单", operationId = "listMyVoucherOrders")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "订单分页", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "分页、状态或券型无效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者会话失效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "身份或商品权威服务不可用", content = @Content(schema = @Schema(implementation = ErrorResult.class)))})
    public Result<PageResult<VoucherOrderVO>> list(
            @Parameter(description = "REFUNDING表示退款/售后聚合页签") @RequestParam(required = false) String status,
            @Parameter(description = "PACKAGE、CASH、DISCOUNT或MULTI_USE") @RequestParam(required = false) String productType,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int size) {
        log.info("[消费者订单列表] 查询分页，page={}，size={}", page, size);
        return Result.ok(service.list(status, productType, page, size));
    }
}
