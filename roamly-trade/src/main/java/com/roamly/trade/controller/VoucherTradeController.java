package com.roamly.trade.controller;

import com.roamly.trade.service.VoucherOrderConfirmationService;
import com.roamly.trade.service.VoucherOrderService;
import com.roamly.trade.service.VoucherPaymentService;

import com.roamly.trade.dto.VoucherOrderCreateDTO;
import com.roamly.trade.dto.VoucherPaymentDTO;
import com.roamly.trade.result.ErrorResult;
import com.roamly.trade.result.Result;
import com.roamly.trade.utils.converter.IdUtils;
import com.roamly.trade.vo.VoucherOrderConfirmationVO;
import com.roamly.trade.vo.VoucherOrderVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** 团购订单公开接口。 */
@Validated
@RestController
@Tag(name = "团购订单与券包")
@SecurityRequirement(name = "BearerAuth")
public class VoucherTradeController {
    private final VoucherOrderConfirmationService service;
    private final VoucherOrderService orders;
    private final VoucherPaymentService payments;

    @Autowired
    public VoucherTradeController(VoucherOrderConfirmationService service, VoucherOrderService orders,
            VoucherPaymentService payments) {
        this.service = service;
        this.orders = orders;
        this.payments = payments;
    }

    VoucherTradeController(VoucherOrderConfirmationService service, VoucherOrderService orders) {
        this(service, orders, null);
    }

    VoucherTradeController(VoucherOrderConfirmationService service) { this(service, null, null); }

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

    /** 创建待支付订单，库存预占和订单写入由短全局事务协调。 */
    @PostMapping("/v1/voucher-products/{productId}/orders")
    @Operation(summary = "创建团购订单", operationId = "createVoucherProductOrder")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "创建成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "商品ID、数量或幂等键无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "商品不存在",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "库存、限购、状态、锁或幂等冲突",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "协调、身份、商品或门店服务不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public ResponseEntity<Result<VoucherOrderVO>> create(
            @Parameter(description = "团购商品ID", required = true) @PathVariable String productId,
            @Valid @RequestBody VoucherOrderCreateDTO request,
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String idempotencyKey) {
        return ResponseEntity.status(HttpStatus.CREATED).body(Result.ok(orders.create(
                IdUtils.parse(productId, "productId"), request.quantity(), idempotencyKey)));
    }

    /** 读取订单当前支付模式和剩余有效期，不改变订单或支付事实。 */
    @PostMapping("/v1/users/me/orders/{orderId}/payments/prepare")
    @Operation(summary = "准备团购订单支付", operationId = "prepareMyVoucherPayment")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "支付能力", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "订单ID无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "订单不存在",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "订单状态或支付期限冲突",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "消费者认证服务不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<com.roamly.trade.vo.VoucherPaymentVO> preparePayment(
            @Parameter(description = "订单ID", required = true) @PathVariable String orderId) {
        return Result.ok(payments.prepare(IdUtils.parse(orderId, "orderId")));
    }

    /** 根据服务端支付模式提交支付；成功返回前全部权威事实必须已全局提交。 */
    @PostMapping("/v1/users/me/orders/{orderId}/payments")
    @Operation(summary = "支付团购订单", operationId = "payMyVoucherOrder")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "支付结果", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "订单ID、支付场景或幂等键无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "订单不存在",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "订单状态、期限或幂等冲突",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "身份、商品、资金或事务服务不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public Result<com.roamly.trade.vo.VoucherPaymentVO> pay(
            @Parameter(description = "订单ID", required = true) @PathVariable String orderId,
            @Valid @RequestBody VoucherPaymentDTO request,
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp = "[A-Za-z0-9._:-]{8,128}") String idempotencyKey) {
        return Result.ok(payments.pay(IdUtils.parse(orderId, "orderId"), request, idempotencyKey));
    }
}
