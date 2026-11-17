package com.roamly.trade.controller.internal;

import com.roamly.trade.service.ConsumptionEligibilityService;
import com.roamly.trade.result.TradeErrorResult;

import com.roamly.api.trade.ConsumptionEligibility;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Positive;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

/** 仅向受信merchant服务提供真实核销资格。 */
@Validated
@RestController
@RequestMapping("/internal/v1/consumption-eligibility")
@SecurityRequirement(name="ServiceIdentity")
@Tag(name="内部消费认证")
@ApiResponses({
    @ApiResponse(responseCode="200",description="返回权威核销资格",useReturnTypeSchema=true),
    @ApiResponse(responseCode="400",description="消费者或门店ID格式无效",content=@Content(schema=@Schema(implementation=TradeErrorResult.class))),
    @ApiResponse(responseCode="401",description="服务身份无效或请求重放",content=@Content(schema=@Schema(implementation=TradeErrorResult.class))),
    @ApiResponse(responseCode="403",description="调用方、能力范围或请求上下文不允许",content=@Content(schema=@Schema(implementation=TradeErrorResult.class))),
    @ApiResponse(responseCode="503",description="服务身份防重放存储不可用",content=@Content(schema=@Schema(implementation=TradeErrorResult.class)))})
public class InternalConsumptionEligibilityController {
    private final ConsumptionEligibilityService service;
    public InternalConsumptionEligibilityController(ConsumptionEligibilityService service) { this.service=service; }

    /** 查询用户在门店的最近真实核销凭证。 */
    @GetMapping("/users/{userId}/shops/{shopId}")
    @Operation(summary="查询消费认证资格",operationId="getConsumptionEligibility")
    public ConsumptionEligibility query(
            @Parameter(description="消费者ID") @PathVariable @Positive Long userId,
            @Parameter(description="门店ID") @PathVariable @Positive Long shopId) {
        return service.query(userId,shopId);
    }
}
