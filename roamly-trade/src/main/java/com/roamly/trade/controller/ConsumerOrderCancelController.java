package com.roamly.trade.controller;

import com.roamly.trade.service.ConsumerOrderCancelService;

import com.roamly.trade.result.ErrorResult;
import com.roamly.trade.utils.converter.IdUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 提供消费者主动取消，成功保持原204且不引入公开幂等键参数。 */
@RestController @Slf4j
@Tag(name = "团购订单与券包") @SecurityRequirement(name = "BearerAuth")
public class ConsumerOrderCancelController {
    private final ConsumerOrderCancelService service;
    public ConsumerOrderCancelController(ConsumerOrderCancelService service) { this.service = service; }

    /** 取消当前用户的待支付订单，并在成功返回前完成库存返还。 */
    @DeleteMapping("/v1/users/me/orders/{orderId}")
    @Operation(summary = "取消待支付订单", operationId = "cancelMyVoucherOrder")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "取消成功"),
        @ApiResponse(responseCode = "400", description = "订单ID无效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者会话失效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "订单不存在或不属于当前用户", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "订单非待支付或状态已变化", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "500", description = "关联商品缺失导致返库失败或内部错误", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "身份或库存服务不可用", content = @Content(schema = @Schema(implementation = ErrorResult.class)))})
    public ResponseEntity<Void> cancel(@Parameter(description = "订单ID", required = true) @PathVariable String orderId) {
        Long id = IdUtils.parse(orderId, "orderId");
        log.info("[主动取消] 取消待支付订单，orderId={}", id);
        service.cancel(id);
        return ResponseEntity.noContent().build();
    }
}
