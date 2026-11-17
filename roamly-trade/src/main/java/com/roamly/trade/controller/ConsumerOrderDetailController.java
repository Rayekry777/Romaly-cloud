package com.roamly.trade.controller;

import com.roamly.trade.service.ConsumerOrderDetailService;

import com.roamly.trade.result.ErrorResult;
import com.roamly.trade.result.Result;
import com.roamly.trade.utils.converter.IdUtils;
import com.roamly.trade.vo.VoucherOrderDetailVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

/** 消费者只读订单详情，其他用户订单按不存在处理。 */
@RestController @Slf4j
@Tag(name = "团购订单与券包") @SecurityRequirement(name = "BearerAuth")
public class ConsumerOrderDetailController {
    private final ConsumerOrderDetailService service;
    public ConsumerOrderDetailController(ConsumerOrderDetailService service) { this.service = service; }

    /** 返回当前用户订单历史、当前展示摘要及序号有序的用户券。 */
    @GetMapping("/v1/users/me/orders/{orderId}")
    @Operation(summary = "查询团购订单详情", operationId = "getMyVoucherOrder")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "订单详情", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "订单ID无效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者会话失效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "订单不存在或不属于当前用户", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "身份或展示权威服务不可用", content = @Content(schema = @Schema(implementation = ErrorResult.class)))})
    public Result<VoucherOrderDetailVO> get(
            @Parameter(description = "订单ID", required = true) @PathVariable String orderId) {
        Long id = IdUtils.parse(orderId, "orderId");
        log.info("[消费者订单详情] 查询详情，orderId={}", id);
        return Result.ok(service.get(id));
    }
}
