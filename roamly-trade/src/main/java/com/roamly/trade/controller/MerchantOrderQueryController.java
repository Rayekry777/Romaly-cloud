package com.roamly.trade.controller;

import com.roamly.trade.service.MerchantOrderQueryService;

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

/** 商户端门店订单查询，服务自行校验实时经营资格与订单读取权限。 */
@RestController @Slf4j
@Tag(name = "商户订单") @SecurityRequirement(name = "BearerAuth")
public class MerchantOrderQueryController {
    private final MerchantOrderQueryService service;
    public MerchantOrderQueryController(MerchantOrderQueryService service) { this.service = service; }

    /** 返回当前权威门店订单的历史摘要。 */
    @GetMapping("/v1/merchant/orders")
    @Operation(summary = "查询门店订单", operationId = "listMerchantOrders")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "门店订单分页", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "状态或分页无效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户会话失效", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "经营资格、账号状态或ORDER_READ拒绝", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "商户绑定门店不存在", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "商户身份权威服务不可用", content = @Content(schema = @Schema(implementation = ErrorResult.class)))})
    public Result<PageResult<VoucherOrderVO>> list(
            @Parameter(description = "六种订单状态精确过滤，REFUNDING不包含其他售后状态") @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        log.info("[商户订单] 查询门店分页，page={}，size={}", page, size);
        return Result.ok(service.list(status, page, size));
    }
}
