package com.roamly.trade;

import com.ray.dto.VoucherOrderCreateDTO;
import com.ray.result.ErrorResult;
import com.ray.result.Result;
import com.ray.utils.converter.IdUtils;
import com.ray.vo.VoucherOrderConfirmationVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 团购订单公开接口；当前切片只提供无副作用的订单确认。 */
@Validated
@RestController
@Tag(name = "团购订单与券包")
@SecurityRequirement(name = "BearerAuth")
public class VoucherTradeController {
    private final VoucherOrderConfirmationService service;

    public VoucherTradeController(VoucherOrderConfirmationService service) {
        this.service = service;
    }

    /** 读取服务端订单确认快照，不占用库存。 */
    @PostMapping("/v1/voucher-products/{productId}/order-confirmations")
    @Operation(summary = "确认团购订单", operationId = "confirmVoucherProductOrder")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "确认成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "商品ID、数量或金额无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "商品不存在或当前不可购买",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "库存或限购冲突",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "500", description = "服务器内部错误",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "身份、商品或门店权威服务不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<VoucherOrderConfirmationVO> confirm(
            @Parameter(description = "团购商品ID", required = true)
            @PathVariable String productId,
            @Valid @RequestBody VoucherOrderCreateDTO request) {
        return Result.ok(service.confirm(IdUtils.parse(productId, "productId"), request.quantity()));
    }
}
