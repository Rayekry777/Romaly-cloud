package com.roamly.product.controller.internal;

import com.roamly.product.event.ProductAuditEventStore;
import com.roamly.product.security.ProductTradeAuthorityService;

import com.roamly.api.product.ProductGlobalOutcomeCommand;
import com.roamly.api.product.ProductPurchaseSnapshot;
import com.roamly.api.product.ProductRedemptionSnapshot;
import com.roamly.api.product.ProductQuantityCommand;
import com.roamly.api.product.ProductQuantityReceipt;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 仅向受信trade服务开放的商品交易权威接口。 */
@Validated
@RestController
@RequestMapping("/internal/v1/products")
@SecurityRequirement(name = "ServiceIdentity")
@Tag(name = "内部商品交易事实")
@ApiResponses({
    @ApiResponse(responseCode = "200", description = "权威事实或命令回执"),
    @ApiResponse(responseCode = "400", description = "请求或幂等键无效"),
    @ApiResponse(responseCode = "401", description = "服务身份无效或请求重放"),
    @ApiResponse(responseCode = "403", description = "调用范围不允许"),
    @ApiResponse(responseCode = "404", description = "商品不存在"),
    @ApiResponse(responseCode = "409", description = "商品不可购买或幂等冲突"),
    @ApiResponse(responseCode = "503", description = "防重放存储不可用")})
public class InternalProductTradeController {
    /** 批量读取当前订单展示摘要，缺失商品不出现在结果中。 */
    @GetMapping("/order-presentations/{productIds}")
    @Operation(operationId = "getProductOrderPresentations", summary = "批量读取订单商品展示摘要")
    public java.util.List<com.roamly.api.product.ProductOrderPresentation> orderPresentations(
            @io.swagger.v3.oas.annotations.Parameter(description = "以连字符连接的1至100个正整数商品ID", example = "31-32")
            @PathVariable @jakarta.validation.constraints.Pattern(
                    regexp = "[1-9][0-9]*(?:-[1-9][0-9]*){0,99}") String productIds) {
        return service.orderPresentations(productIds);
    }

    private final ProductTradeAuthorityService service;
    private final ProductAuditEventStore events;

    public InternalProductTradeController(ProductTradeAuthorityService service,
            ProductAuditEventStore events) {
        this.service = service;
        this.events = events;
    }

    @GetMapping("/{productId}/purchase-snapshot")
    @Operation(operationId = "getProductPurchaseSnapshot", summary = "读取交易商品购买快照")
    public ProductPurchaseSnapshot snapshot(@PathVariable @Positive Long productId) {
        return service.snapshot(productId);
    }

    /** 提供历史订单所关联商品的当前摘要，不执行可购买判断。 */
    @GetMapping("/{productId}/order-summary")
    @Operation(operationId = "getProductOrderSummary", summary = "读取订单当前商品摘要")
    public com.roamly.api.product.ProductOrderSummary orderSummary(@PathVariable @Positive Long productId) {
        return service.orderSummary(productId);
    }

    @GetMapping("/{productId}/redemption-snapshot")
    @Operation(operationId = "getProductRedemptionSnapshot", summary = "读取核销商品展示快照")
    public ProductRedemptionSnapshot redemptionSnapshot(@PathVariable @Positive Long productId) {
        return service.redemptionSnapshot(productId);
    }

    @PostMapping("/{productId}/stock-reservations")
    @Operation(operationId = "reserveProductStock", summary = "幂等预占商品库存")
    public ProductQuantityReceipt reserve(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String key,
            @PathVariable @Positive Long productId,
            @Valid @RequestBody ProductQuantityCommand command) {
        return service.reserve(caller, key, productId, command);
    }

    @PostMapping("/{productId}/stock-restorations")
    @Operation(operationId = "restoreProductStock", summary = "幂等返还商品库存")
    public ProductQuantityReceipt restore(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String key,
            @PathVariable @Positive Long productId,
            @Valid @RequestBody ProductQuantityCommand command) {
        return service.restore(caller, key, productId, command);
    }

    @PostMapping("/{productId}/sales-confirmations")
    @Operation(operationId = "confirmProductSold", summary = "幂等确认商品销量")
    public ProductQuantityReceipt confirmSold(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String key,
            @PathVariable @Positive Long productId,
            @Valid @RequestBody ProductQuantityCommand command) {
        return service.confirmSold(caller, key, productId, command);
    }

    /** 仅在发起方全局事务切面成功返回后开放同XID的product Outbox。 */
    @PostMapping("/outbox/global-commits")
    @Operation(operationId = "confirmProductGlobalCommit", summary = "确认商品分支全局事务已提交")
    public void confirmGlobalCommit(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody ProductGlobalOutcomeCommand command) {
        events.markGlobalCommitted(command.xid());
    }
}
