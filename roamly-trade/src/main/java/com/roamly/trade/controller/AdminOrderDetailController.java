package com.roamly.trade.controller;

import com.roamly.trade.service.AdminOrderDetailService;

import com.roamly.trade.result.ErrorResult;
import com.roamly.trade.result.Result;
import com.roamly.trade.utils.converter.IdUtils;
import com.roamly.trade.vo.VoucherOrderDetailVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** 提供原管理端订单详情，展示摘要不能覆盖交易历史事实。 */
@RestController
@Slf4j
@Tag(name = "管理端订单")
@SecurityRequirement(name = "BearerAuth")
public class AdminOrderDetailController {
    private final AdminOrderDetailService service;

    public AdminOrderDetailController(AdminOrderDetailService service) { this.service = service; }

    /** 返回订单历史快照、当前商品与门店摘要以及服务端时间。 */
    @GetMapping("/v1/admin/orders/{id}")
    @Operation(summary = "查询订单详情", operationId = "getAdminOrder")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "订单详情", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "订单ID无效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录失效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "无交易读取权限或需先改密", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "订单不存在", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "身份或展示权威服务不可用", content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<VoucherOrderDetailVO> get(
            @Parameter(description = "订单ID", required = true) @PathVariable String id) {
        Long orderId = IdUtils.parse(id, "orderId");
        log.info("[管理端订单] 查询详情，orderId={}", orderId);
        return Result.ok(service.get(orderId));
    }
}
