package com.roamly.finance.controller.internal;

import com.roamly.finance.service.RedemptionFinancialContextService;

import com.roamly.api.finance.RedemptionFinancialContext;
import com.roamly.api.finance.RedemptionFinancialContextQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;

/** 独立只读服务身份保护的核销退款/结算上下文，不接收外部Bearer。 */
@RestController
@SecurityRequirement(name = "ServiceIdentity") @Tag(name = "内部核销资金查询")
public class InternalRedemptionFinancialContextController {
    private static final Logger log = LoggerFactory.getLogger(InternalRedemptionFinancialContextController.class);
    private final RedemptionFinancialContextService service;
    public InternalRedemptionFinancialContextController(RedemptionFinancialContextService service) { this.service = service; }

    /** 批量返回trade已授权核销引用的资金展示状态。 */
    @PostMapping("/internal/v1/redemptions/financial-contexts")
    @Operation(operationId = "queryRedemptionFinancialContexts",summary = "批查核销资金权威状态")
    @ApiResponses({
        @ApiResponse(responseCode = "200",description = "与输入顺序一致的完整上下文",useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400",description = "引用非法、重复或超过100项"),
        @ApiResponse(responseCode = "401",description = "只读服务身份无效或重放"),
        @ApiResponse(responseCode = "403",description = "调用者、范围或上下文不允许"),
        @ApiResponse(responseCode = "413",description = "正文超过16KiB"),
        @ApiResponse(responseCode = "503",description = "防重放存储不可用")})
    public List<RedemptionFinancialContext> query(@Valid @RequestBody RedemptionFinancialContextQuery query) {
        log.info("[核销资金查询] 批量读取权威状态，count={}",query.items()==null ? 0 : query.items().size());
        return service.query(query);
    }
}
