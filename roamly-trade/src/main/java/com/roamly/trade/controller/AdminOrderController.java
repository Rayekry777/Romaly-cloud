package com.roamly.trade.controller;

import com.roamly.trade.service.AdminOrderQueryService;

import com.roamly.trade.result.ErrorResult;
import com.roamly.trade.result.PageResult;
import com.roamly.trade.result.Result;
import com.roamly.trade.vo.VoucherOrderVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 提供原管理端订单列表，只查询trade自有订单事实。 */
@RestController
@Slf4j
@Tag(name = "管理端订单")
@SecurityRequirement(name = "BearerAuth")
public class AdminOrderController {
    private final AdminOrderQueryService service;

    public AdminOrderController(AdminOrderQueryService service) { this.service = service; }

    /** 查询管理端订单分页；权限由identity实时权威校验。 */
    @GetMapping("/v1/admin/orders")
    @Operation(summary = "查询订单列表", operationId = "listAdminOrders")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "订单分页", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "分页或状态无效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录失效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "无交易只读权限或需先改密", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证依赖不可用", content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<PageResult<VoucherOrderVO>> list(
            @Parameter(description = "订单状态，空白表示全部") @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        log.info("[管理端订单] 查询列表，page={}，size={}", page, size);
        return Result.ok(service.list(status, page, size));
    }
}
